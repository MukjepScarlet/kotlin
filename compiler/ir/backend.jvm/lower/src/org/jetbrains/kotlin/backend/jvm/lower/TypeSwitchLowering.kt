/*
 * Copyright 2010-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license
 * that can be found in the license/LICENSE.txt file.
 */

package org.jetbrains.kotlin.backend.jvm.lower

import org.jetbrains.kotlin.backend.common.FileLoweringPass
import org.jetbrains.kotlin.backend.common.IrElementTransformerVoidWithContext
import org.jetbrains.kotlin.backend.common.IrWhenUtils
import org.jetbrains.kotlin.backend.jvm.JvmBackendContext
import org.jetbrains.kotlin.backend.jvm.JvmLoweredDeclarationOrigin
import org.jetbrains.kotlin.backend.jvm.JvmLoweredStatementOrigin
import org.jetbrains.kotlin.backend.jvm.ir.JvmIrBuilder
import org.jetbrains.kotlin.backend.jvm.ir.createJvmIrBuilder
import org.jetbrains.kotlin.backend.jvm.ir.defaultValue
import org.jetbrains.kotlin.codegen.intrinsics.TypeIntrinsics
import org.jetbrains.kotlin.config.JvmWhenGenerationScheme
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.IrBuiltIns
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.UNDEFINED_OFFSET
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.addValueParameter
import org.jetbrains.kotlin.ir.builders.declarations.buildFun
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.symbols.IrValueSymbol
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.isBoolean
import org.jetbrains.kotlin.ir.types.isNothing
import org.jetbrains.kotlin.ir.types.isUnit
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.ir.visitors.transformChildrenVoid
import org.jetbrains.kotlin.name.Name
import org.jetbrains.org.objectweb.asm.Handle
import org.jetbrains.org.objectweb.asm.Opcodes

private const val TYPE_SWITCH_CODE_FOR_NULL = -1

/**
 * Optimizes generation of type-checking 'when' expressions to 'invokedynamic' of Java's 'SwitchBootstrap.typeSwitch(..)' method followed
 * by a simple 'uint'-based switch. Requires target JVM 21+.
 *
 * A branch guard (`is T if cond`) is lowered the way javac lowers `case T t when cond`: one bootstrap label per branch, in source order
 * (same types are not merged — a later supertype check must run before a repeated type), and a `restart` index. `typeSwitch` is called in
 * a loop; a failing guard sets `restart` to the next label and tries again. The guard runs only after its type has matched.
 *
 * `typeSwitch(null, *)` is always -1, and a miss is always `labels.size`, so a guard on `null`, `is T?`, or `else` would spin forever.
 * Those branches keep the inline instanceof lowering for the whole `when`. A constant-true guard is not a guard; a constant-false guard
 * on a pure type pattern never matches and is dropped (KT-78677).
 */
internal class TypeSwitchLowering(val context: JvmBackendContext) : FileLoweringPass, IrElementTransformerVoidWithContext() {
    /**
     * Inline calls inside the restart loop ask every enclosing loop for a non-null label
     * (`IrLoop.nonLocalReturnLabel`). Nested whens need distinct labels so those maps do not collide.
     */
    private var typeSwitchLoopLabel = 0

    override fun lower(irFile: IrFile) {
        if (context.config.whenGenerationScheme == JvmWhenGenerationScheme.INDY)
            irFile.transformChildrenVoid(this)
    }

    override fun visitWhen(expression: IrWhen): IrExpression {
        // top-down transformation is required because of potential flattening nested IrWhen
        val typeSwitchDataOrNull = getTypeSwitchDataOrNull(expression, context.irBuiltIns)

        val newExpression =
            if (typeSwitchDataOrNull == null) expression
            else transformToTypeSwitch(expression, typeSwitchDataOrNull)
        return newExpression.also { it.transformChildrenVoid(this) }
    }

    /**
     * A single type- or null-checking condition from the original 'when', with the corresponding code
     * returned by `typeSwitch` dynamic call.
     */
    private class SwitchCondition(
        val code: Int,
        val originalBranchCondition: IrExpression
    )

    /** Real (non-constant) guard of one type label. [restartIndex] is the next `typeSwitch` start index. */
    private class BranchGuard(
        val guard: IrExpression,
        val restartIndex: Int,
    )

    private enum class ConditionKind {
        NULL_CHECK,
        INSTANCEOF,
        INSTANCEOF_NULLABLE,
    }

    /**
     * Data required for the transformation of a single original 'when'.
     */
    private class TypeSwitchData(
        val subjectVar: IrValueSymbol,
        val subjectType: IrType,
        val orderedCheckedTypes: List<IrType>,
        val branchToSwitchConditions: Map<IrBranch, List<SwitchCondition>>,
        val branchGuards: Map<IrBranch, BranchGuard>,
    )

    private sealed interface PeeledGuard {
        class Checked(val pattern: IrExpression, val guard: IrExpression?) : PeeledGuard

        /** `pattern && false` — the branch never matches. [pattern] is kept so side effects can force a fallback. */
        class Never(val pattern: IrExpression) : PeeledGuard
    }

    /**
     * If a given 'when' can be transformed to a typeSwitch + integer switch, returns the data required for
     * the transformation. Otherwise, returns `null`.
     */
    private fun getTypeSwitchDataOrNull(whenExpression: IrWhen, irBuiltins: IrBuiltIns): TypeSwitchData? {

        // for a given argument of type-checking or null-checking, tries to extract the corresponding
        // checked 'subject' argument (IrGetValue) that can be wrapped to extra IMPLICIT_CAST
        fun tryUnwrapSubject(argument: IrExpression?): IrGetValue? = when (argument) {
            is IrGetValue -> argument
            is IrTypeOperatorCall if argument.operator == IrTypeOperator.IMPLICIT_CAST -> tryUnwrapSubject(argument.argument)
            else -> null
        }

        fun unwrapSubject(argument: IrExpression?): IrGetValue = tryUnwrapSubject(argument)
            ?: throw IllegalStateException("Failed to unwrap subject from argument $argument")

        fun isSubjectCandidate(argument: IrExpression?): Boolean = tryUnwrapSubject(argument) != null

        fun argumentsAreSubjectAndNullConst(arg1: IrExpression?, arg2: IrExpression?) =
            isSubjectCandidate(arg1) && arg2?.isNullConst() ?: false

        fun argumentsAreSubjectAndNullConst(arguments: List<IrExpression?>) =
            arguments.size == 2 && (
                    argumentsAreSubjectAndNullConst(arguments[0], arguments[1]) ||
                            argumentsAreSubjectAndNullConst(arguments[1], arguments[0]))

        fun isEqualsToNull(condition: IrExpression): Boolean =
            condition is IrCall && condition.symbol == irBuiltins.eqeqSymbol && argumentsAreSubjectAndNullConst(condition.arguments)

        fun isInstanceof(condition: IrExpression): Boolean =
            condition is IrTypeOperatorCall && condition.operator == IrTypeOperator.INSTANCEOF && isSubjectCandidate(condition.argument)

        fun getInstanceofConditionFromInstanceofNullable(condition: IrExpression) =
            (condition as? IrWhen)?.branches?.mapNotNull {
                when {
                    isInstanceof(it.condition) -> it.condition
                    isInstanceof(it.result) -> it.result
                    else -> null
                }
            }?.firstOrNull()
                ?: throw IllegalStateException("Unexpected IR for when condition of INSTANCEOF_NULLABLE kind: $condition")

        // extracts potential 'when' subject from the given condition of the known supported kind
        fun getSubject(condition: IrExpression, kind: ConditionKind): IrGetValue = when (kind) {
            ConditionKind.INSTANCEOF -> unwrapSubject((condition as IrTypeOperatorCall).argument)
            ConditionKind.NULL_CHECK -> {
                val arguments = (condition as IrCall).arguments
                when {
                    arguments[0]?.isNullConst() ?: false -> unwrapSubject(arguments[1])
                    arguments[1]?.isNullConst() ?: false -> unwrapSubject(arguments[0])
                    else -> throw IllegalStateException("Unexpected arguments for EqualsToNull condition: $arguments")
                }
            }
            ConditionKind.INSTANCEOF_NULLABLE ->
                getSubject(getInstanceofConditionFromInstanceofNullable(condition), ConditionKind.INSTANCEOF)
        }

        fun isInstanceofNullable(condition: IrExpression): Boolean {
            if (condition !is IrWhen || condition.branches.size != 2 || !condition.type.isBoolean()) return false
            if (!condition.branches.all { it.condition.isTrueConst() || it.result.isTrueConst() }) return false

            val actualConditions = condition.branches.map { if (it.condition.isTrueConst()) it.result else it.condition }
            val instanceOfCondition = actualConditions.find { isInstanceof(it) } ?: return false
            val equalsNullCondition = actualConditions.find { isEqualsToNull(it) } ?: return false

            val instanceOfSubject = getSubject(instanceOfCondition, ConditionKind.INSTANCEOF)
            val equalsNullSubject = getSubject(equalsNullCondition, ConditionKind.NULL_CHECK)
            return instanceOfSubject.symbol == equalsNullSubject.symbol
        }

        fun isIneligibleTypeForTypeSwitch(type: IrType): Boolean =
            type.isReifiedTypeParameter || TypeIntrinsics.isIntrinsicRequiredForInstanceOf(type)

        // `is T if g` is `andand(is T, g)` after JvmOptimizationLowering (or an ANDAND when if that pass did not run).
        // A constant-true guard is the same as no guard. A constant-false guard never matches.
        fun peelGuard(condition: IrExpression): PeeledGuard {
            val patternAndGuard: Pair<IrExpression, IrExpression>? = when {
                condition is IrCall && condition.symbol == irBuiltins.andandSymbol -> {
                    val pattern = condition.arguments.getOrNull(0) ?: return PeeledGuard.Checked(condition, null)
                    val guard = condition.arguments.getOrNull(1) ?: return PeeledGuard.Checked(condition, null)
                    pattern to guard
                }
                condition is IrWhen && condition.origin == IrStatementOrigin.ANDAND && condition.branches.size == 2 -> {
                    val thenBranch = condition.branches[0]
                    thenBranch.condition to thenBranch.result
                }
                else -> null
            }
            if (patternAndGuard == null) return PeeledGuard.Checked(condition, null)
            val pattern = patternAndGuard.first
            val guard = patternAndGuard.second
            return when {
                guard.isTrueConst() -> PeeledGuard.Checked(pattern, null)
                guard.isFalseConst() -> PeeledGuard.Never(pattern)
                else -> PeeledGuard.Checked(pattern, guard)
            }
        }

        /**
         * Parses [pattern] as type/null checks starting at label index [startIndex].
         * Does not update outer state. Returns null when the pattern cannot use `typeSwitch`.
         */
        fun parsePattern(pattern: IrExpression, startIndex: Int, expectedSubject: IrGetValue?): PatternParse? {
            val conditions = IrWhenUtils.matchConditions(irBuiltins.ororSymbol, pattern) { true } ?: return null
            var subject = expectedSubject
            val switchConditions = mutableListOf<SwitchCondition>()
            val checkedTypes = mutableListOf<IrType>()
            var nextIndex = startIndex
            var matchesNull = false
            for (condition in conditions) {
                val kind = when {
                    isEqualsToNull(condition) -> ConditionKind.NULL_CHECK
                    isInstanceof(condition) -> ConditionKind.INSTANCEOF
                    isInstanceofNullable(condition) -> ConditionKind.INSTANCEOF_NULLABLE
                    else -> return null
                }
                val conditionSubject = getSubject(condition, kind)
                if (subject != null && subject.symbol != conditionSubject.symbol) return null
                subject = conditionSubject

                if (kind == ConditionKind.INSTANCEOF || kind == ConditionKind.INSTANCEOF_NULLABLE) {
                    val instanceofCondition = if (kind == ConditionKind.INSTANCEOF)
                        condition
                    else
                        getInstanceofConditionFromInstanceofNullable(condition)
                    val type = (instanceofCondition as IrTypeOperatorCall).typeOperand
                    if (isIneligibleTypeForTypeSwitch(type)) return null
                    switchConditions.add(SwitchCondition(nextIndex++, condition))
                    checkedTypes += type
                }
                if (kind == ConditionKind.NULL_CHECK || kind == ConditionKind.INSTANCEOF_NULLABLE) {
                    switchConditions.add(SwitchCondition(TYPE_SWITCH_CODE_FOR_NULL, condition))
                    matchesNull = true
                }
            }
            if (subject == null || switchConditions.isEmpty()) return null
            return PatternParse(subject, switchConditions, checkedTypes, matchesNull)
        }

        val nonElseBranches = whenExpression.branches.filterNot { isElseBranch(it) }

        var whenSubject: IrGetValue? = null
        val orderedCheckedTypes = arrayListOf<IrType>()
        val branchToSwitchConditions = mutableMapOf<IrBranch, MutableList<SwitchCondition>>()
        val branchGuards = mutableMapOf<IrBranch, BranchGuard>()
        var nextTypeIndex = 0
        var hasNullChecks = false

        for (branch in nonElseBranches) {
            // `else if false`, or any other branch whose condition is the constant false, never matches and has no effects.
            if (branch.condition.isFalseConst()) continue

            when (val peeled = peelGuard(branch.condition)) {
                is PeeledGuard.Never -> {
                    // Drop a dead `is T if false` / `null if false`. If the pattern is not a pure type check
                    // (for example `equals`), falling back preserves its side effects.
                    val parsed = parsePattern(peeled.pattern, nextTypeIndex, whenSubject) ?: return null
                    whenSubject = parsed.subject
                    continue
                }
                is PeeledGuard.Checked -> {
                    val guard = peeled.guard
                    val parsed = parsePattern(peeled.pattern, nextTypeIndex, whenSubject) ?: return null
                    if (guard != null) {
                        // One label per guarded branch. A guard on null / `is T?` retries the same -1 result forever.
                        if (parsed.matchesNull || parsed.checkedTypes.size != 1 || parsed.conditions.size != 1) return null
                    }
                    whenSubject = parsed.subject
                    nextTypeIndex += parsed.checkedTypes.size
                    orderedCheckedTypes += parsed.checkedTypes
                    if (parsed.matchesNull) hasNullChecks = true
                    branchToSwitchConditions[branch] = parsed.conditions.toMutableList()
                    if (guard != null) {
                        val typeCode = parsed.conditions.single().code
                        branchGuards[branch] = BranchGuard(guard, typeCode + 1)
                    }
                }
            }
        }

        val typeChecksThreshold = if (hasNullChecks) 1 else 2
        if (whenSubject == null || orderedCheckedTypes.size < typeChecksThreshold) {
            // for switches with only one type check, there is not much sense of using typeSwitch
            return null
        }

        return TypeSwitchData(whenSubject.symbol, whenSubject.type, orderedCheckedTypes, branchToSwitchConditions, branchGuards)
    }

    private class PatternParse(
        val subject: IrGetValue,
        val conditions: List<SwitchCondition>,
        val checkedTypes: List<IrType>,
        val matchesNull: Boolean,
    )

    /**
     * Perform the actual transformation of the given original 'when', using the given data.
     */
    private fun transformToTypeSwitch(whenExpression: IrWhen, typeSwitchData: TypeSwitchData): IrExpression {
        // Constant-false branches are absent from the map. Leaving them in place would stop tableswitch generation.
        whenExpression.branches.removeIf { branch ->
            !isElseBranch(branch) && branch !in typeSwitchData.branchToSwitchConditions
        }
        return if (typeSwitchData.branchGuards.isEmpty())
            transformSimpleTypeSwitch(whenExpression, typeSwitchData)
        else
            transformGuardedTypeSwitch(whenExpression, typeSwitchData)
    }

    /** Unguarded (or constant-true-guard) when: one `typeSwitch` from restart 0, then an integer switch. */
    private fun transformSimpleTypeSwitch(whenExpression: IrWhen, typeSwitchData: TypeSwitchData): IrExpression =
        context.createJvmIrBuilder(currentScope!!, whenExpression).run {
            val indyIntrinsicCall = createTypeSwitchIndyCall(typeSwitchData, irInt(0))
            val typeSwitchResultVar = scope.createTemporaryVariable(indyIntrinsicCall, "typeSwitchCallResult")

            for (branch in whenExpression.branches) {
                if (isElseBranch(branch)) continue
                val switchConditions = typeSwitchData.branchToSwitchConditions[branch]
                    ?: error("No switch conditions for branch:\n${branch.dump()}")
                branch.condition = createTypeCondition(typeSwitchResultVar, switchConditions)
            }
            whenExpression.origin = JvmLoweredStatementOrigin.WHEN_AS_TYPE_SWITCH

            irBlock {
                +typeSwitchResultVar
                +whenExpression
            }
        }

    /**
     * Guarded when, matching javac's `case T when cond` loop:
     *
     * ```
     * var restart = 0
     * while (true) {
     *   val r = typeSwitch(subject, restart)
     *   when (r) {
     *     i -> if (guard) { result = body; break } else restart = i + 1
     *     else -> { result = elseBody; break }
     *   }
     * }
     * ```
     *
     * `break` / `continue` / `return` in a branch body already target their original loops or the function.
     */
    private fun transformGuardedTypeSwitch(whenExpression: IrWhen, typeSwitchData: TypeSwitchData): IrExpression {
        val originalType = whenExpression.type
        val produceValue = !originalType.isUnit() && !originalType.isNothing()
        return context.createJvmIrBuilder(currentScope!!, whenExpression).run {
            val resultDefault = if (produceValue) {
                originalType.defaultValue(UNDEFINED_OFFSET, UNDEFINED_OFFSET, backendContext)
            } else {
                null
            }
            irBlock(resultType = originalType) {
                val restartVar = createTmpVariable(irInt(0), "restart", isMutable = true)
                val resultVar = if (resultDefault != null) {
                    irTemporary(resultDefault, "typeSwitchResult", originalType, isMutable = true)
                } else {
                    null
                }
                val loop = irWhile()
                loop.condition = irTrue()
                loop.label = "typeSwitch${typeSwitchLoopLabel++}"
                val indyCall = this@run.createTypeSwitchIndyCall(typeSwitchData, irGet(restartVar))
                loop.body = irBlock {
                    val typeSwitchResultVar = createTmpVariable(indyCall, "typeSwitchCallResult")
                    this@run.rewriteBranchesForGuardLoop(
                        whenExpression, typeSwitchResultVar, restartVar, resultVar, loop, typeSwitchData,
                    )
                    +whenExpression
                }
                +loop
                when {
                    resultVar != null -> +irGet(resultVar)
                    originalType.isNothing() -> +irCall(context.irBuiltIns.noWhenBranchMatchedExceptionSymbol)
                }
            }
        }
    }

    private fun JvmIrBuilder.rewriteBranchesForGuardLoop(
        whenExpression: IrWhen,
        typeSwitchResultVar: IrVariable,
        restartVar: IrVariable,
        resultVar: IrVariable?,
        loop: IrLoop,
        typeSwitchData: TypeSwitchData,
    ) {
        at(whenExpression.startOffset, whenExpression.endOffset)
        whenExpression.type = context.irBuiltIns.unitType
        whenExpression.origin = JvmLoweredStatementOrigin.WHEN_AS_TYPE_SWITCH
        val hadElse = whenExpression.branches.any { isElseBranch(it) }
        for (branch in whenExpression.branches) {
            if (isElseBranch(branch)) {
                branch.result = breakFromTypeSwitch(loop, resultVar, branch.result)
                continue
            }
            val switchConditions = typeSwitchData.branchToSwitchConditions[branch]
                ?: error("No switch conditions for branch:\n${branch.dump()}")
            val originalResult = branch.result
            branch.condition = createTypeCondition(typeSwitchResultVar, switchConditions)
            val guard = typeSwitchData.branchGuards[branch]
            branch.result = if (guard == null) {
                breakFromTypeSwitch(loop, resultVar, originalResult)
            } else {
                irIfThenElse(
                    context.irBuiltIns.unitType,
                    guard.guard,
                    breakFromTypeSwitch(loop, resultVar, originalResult),
                    irSet(restartVar.symbol, irInt(guard.restartIndex)),
                )
            }
        }
        if (!hadElse) {
            // No match (including null, which is always -1) must leave the loop. A Unit when has nothing to assign;
            // a value when is exhaustive and should already have an else, but a throw keeps the result local initialized.
            val filler: IrExpression? = if (resultVar != null) irCall(context.irBuiltIns.noWhenBranchMatchedExceptionSymbol) else null
            whenExpression.branches += irElseBranch(breakFromTypeSwitch(loop, resultVar, filler))
        }
    }

    /** On a successful match: assign the branch value (when the when is an expression) and break out of the restart loop. */
    private fun JvmIrBuilder.breakFromTypeSwitch(
        loop: IrLoop,
        resultVar: IrVariable?,
        value: IrExpression?,
    ): IrExpression = irBlock(resultType = context.irBuiltIns.unitType) {
        if (resultVar != null && value != null) {
            +irSet(resultVar.symbol, value)
        } else if (value != null) {
            +value.coerceToUnit(context.irBuiltIns)
        }
        +irBreak(loop)
    }

    private fun JvmIrBuilder.createTypeSwitchIndyCall(typeSwitchData: TypeSwitchData, restart: IrExpression): IrExpression {
        val bootstrapMethodArguments = typeSwitchData.orderedCheckedTypes.map(::kClassReference)

        val dynamicTypeSwitchFunc = context.irFactory.buildFun {
            name = Name.identifier("typeSwitch")
            returnType = context.irBuiltIns.intType
            origin = JvmLoweredDeclarationOrigin.INVOKEDYNAMIC_CALL_TARGET
            visibility = DescriptorVisibilities.PRIVATE
        }.apply {
            parent = backendContext.symbols.kotlinJvmInternalInvokeDynamicPackage
            addValueParameter("obj", context.irBuiltIns.anyNType, IrDeclarationOrigin.STUB_FOR_TYPE_SWITCH)
            addValueParameter(name = "restart", context.irBuiltIns.intType, IrDeclarationOrigin.STUB_FOR_TYPE_SWITCH)
        }

        return at(UNDEFINED_OFFSET, UNDEFINED_OFFSET).run {
            irCall(backendContext.symbols.jvmIndyIntrinsic, context.irBuiltIns.intType).apply {
                arguments[0] = irCall(dynamicTypeSwitchFunc).apply {
                    arguments[0] = irGet(typeSwitchData.subjectType, typeSwitchData.subjectVar)
                    arguments[1] = restart
                }
                arguments[1] = jvmMethodHandle(jdkTypeSwitchHandle)
                arguments[2] = irVararg(context.irBuiltIns.anyType, bootstrapMethodArguments)
                origin = JvmLoweredStatementOrigin.WHEN_AS_TYPE_SWITCH
            }
        }
    }

    fun <R> JvmIrBuilder.at(element: IrElement, action: JvmIrBuilder.() -> R): R =
        at(element.startOffset, element.endOffset).action()

    // creates 'tempVar == switchCondition.code' condition, with offsets of the corresponding original condition
    private fun JvmIrBuilder.createEqualToIndexCondition(tempVar: IrVariable, switchCondition: SwitchCondition) =
        at(switchCondition.originalBranchCondition) {
            irCall(context.irBuiltIns.eqeqSymbol).apply {
                arguments[0] = irGet(tempVar)
                arguments[1] = irInt(switchCondition.code)
            }
        }

    // creates 'tempVar == code1 || tempVar == code2 || ... ' condition, using codes and offsets from the given
    // list of SwitchConditions
    private fun JvmIrBuilder.createTypeCondition(tempVar: IrVariable, switchConditions: List<SwitchCondition>): IrExpression {
        assert(switchConditions.isNotEmpty()) { "switchConditions cannot be empty" }
        return switchConditions
            .map { createEqualToIndexCondition(tempVar, it) }
            .reduce { acc, condition ->
                irCall(context.irBuiltIns.ororSymbol).apply {
                    arguments[0] = acc
                    arguments[1] = condition
                    startOffset = minOf(acc.startOffset, condition.startOffset)
                    endOffset = maxOf(acc.endOffset, condition.endOffset)
                }
            }
    }

    private val jdkTypeSwitchHandle = Handle(
        Opcodes.H_INVOKESTATIC,
        "java/lang/runtime/SwitchBootstraps",
        "typeSwitch",
        "(Ljava/lang/invoke/MethodHandles\$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;[Ljava/lang/Object;)Ljava/lang/invoke/CallSite;",
        false
    )
}
