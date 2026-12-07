/*
 * Copyright 2010-2022 JetBrains s.r.o. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package org.jetbrains.kotlin.backend.jvm.lower

import org.jetbrains.kotlin.backend.common.FileLoweringPass
import org.jetbrains.kotlin.backend.common.IrElementTransformerVoidWithContext
import org.jetbrains.kotlin.backend.common.ir.inline
import org.jetbrains.kotlin.backend.common.lower.createIrBuilder
import org.jetbrains.kotlin.backend.jvm.JvmBackendContext
import org.jetbrains.kotlin.ir.builders.createTmpVariable
import org.jetbrains.kotlin.ir.builders.irBlock
import org.jetbrains.kotlin.ir.declarations.IrDeclaration
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.util.defaultType
import org.jetbrains.kotlin.ir.util.invokeFunction
import org.jetbrains.kotlin.ir.util.isFunctionalTypeInvoke
import org.jetbrains.kotlin.ir.util.isKMutableProperty
import org.jetbrains.kotlin.ir.util.isKProperty
import org.jetbrains.kotlin.ir.util.parentClassOrNull
import org.jetbrains.kotlin.ir.visitors.IrTransformer
import org.jetbrains.kotlin.util.OperatorNameConventions

/**
 * Inlines a callable reference or a SAM conversion that is invoked directly:
 * `lambda()`, `::foo()`, `Sam { body }.sam()`, `::prop.get()`.
 *
 * The reference is not materialized. The call becomes the body of [IrRichCallableReference.invokeFunction]
 * (the getter, for a property reference).
 */
internal class DirectInvokeLowering(private val context: JvmBackendContext) : FileLoweringPass, IrElementTransformerVoidWithContext() {
    override fun lower(irFile: IrFile) = irFile.transformChildrenVoid()

    override fun visitCall(expression: IrCall): IrExpression {
        val function = expression.symbol.owner
        val receiver = expression.dispatchReceiver as? IrRichCallableReference<*> ?: return super.visitCall(expression)
        if (!isDirectCallableReferenceCall(receiver, function)) return super.visitCall(expression)
        val implementation = receiver.invokeFunction
        // Local delegated property accessors are created without a body; there is nothing to inline.
        if (implementation.body == null) return super.visitCall(expression)

        val callArguments = expression.arguments.drop(1)
        // Fall back when the shapes do not line up, instead of inlining into the wrong parameters.
        if (implementation.parameters.size != receiver.boundValues.size + callArguments.size) {
            return super.visitCall(expression)
        }

        val result = context.createIrBuilder(currentScope!!.scope.scopeOwnerSymbol).run {
            val lambdaParams = mutableSetOf<IrVariable>()
            irBlock {
                assert(expression.arguments.isNotEmpty()) { "Directly invoked callable reference must have a receiver argument" }
                val arguments = if (receiver is IrRichFunctionReference && receiver.origin == IrStatementOrigin.LAMBDA) {
                    // When inlining directly invoked lambdas, preserve parameter names and forbid their elimination,
                    // so we keep them in LVT and do not lose any debug info.
                    require(receiver.boundValues.isEmpty()) { "Lambda-originated function reference can't have bound values" }
                    implementation.parameters.zip(callArguments).map { [parameter, argument] ->
                        require(argument != null) { "Unexpected null argument of direct lambda invocation" }
                        scope.createTemporaryVariable(
                            argument,
                            nameHint = parameter.name.identifierOrNullIfSpecial,
                            inventUniqueName = false
                        ).also { lambdaParam ->
                            lambdaParam.origin = parameter.origin
                            lambdaParams.add(lambdaParam)
                            +lambdaParam
                        }
                    }
                } else {
                    (receiver.boundValues + callArguments.requireNoNulls()).map(::createTmpVariable)
                }
                +implementation.inline(currentDeclarationParent!!, arguments)
            }   // We had to create temporary variables to use IrFunction.inline().
                // If the arguments were constant, futher optimizations (e.g. FlattenStringConcatenationLowering) might fail to trigger.
                // (see codegen/box/directInvokeOptimization/unboundMemberRef.kt for example)
                // Here we optimize such newly created useless variables out.
                .transform(object : IrTransformer<IrDeclaration?>() {
                    override fun visitGetValue(expression: IrGetValue, data: IrDeclaration?) =
                        optimizeGetValue(expression) { it in lambdaParams }

                    override fun visitBlock(expression: IrBlock, data: IrDeclaration?): IrExpression {
                        expression.transformChildren(this, data)
                        removeUnnecessaryTemporaryVariables(expression.statements) { it in lambdaParams }
                        return expression
                    }
                }, null)
        }

        result.transformChildrenVoid()
        return result
    }

    private fun isDirectCallableReferenceCall(receiver: IrRichCallableReference<*>, function: IrSimpleFunction): Boolean =
        when (receiver) {
            is IrRichFunctionReference ->
                function.symbol.isFunctionalTypeInvoke || function.implementsSamOf(receiver)
            is IrRichPropertyReference -> function.isPropertyGetter(receiver)
        }

    /**
     * `Sam { ... }.sam()`: the called function is the fun interface method the reference implements.
     * `FunctionN.invoke` is handled by [org.jetbrains.kotlin.ir.symbols.IrFunctionSymbol.isFunctionalTypeInvoke].
     */
    private fun IrSimpleFunction.implementsSamOf(reference: IrRichFunctionReference): Boolean {
        val sam = reference.overriddenFunctionSymbol
        if (sam.owner.symbol.isFunctionalTypeInvoke) return false
        return symbol == sam || sam in overriddenSymbols || symbol in sam.owner.overriddenSymbols
    }

    /** `::prop.get()` / `receiver::prop.get()`, including mutable properties. */
    private fun IrSimpleFunction.isPropertyGetter(reference: IrRichPropertyReference): Boolean {
        if (name != OperatorNameConventions.GET) return false
        if (reference.type.isKProperty() || reference.type.isKMutableProperty()) return true
        val parentType = parentClassOrNull?.defaultType ?: return false
        return parentType.isKProperty() || parentType.isKMutableProperty()
    }
}
