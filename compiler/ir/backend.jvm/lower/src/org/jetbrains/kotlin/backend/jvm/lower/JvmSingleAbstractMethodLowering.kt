/*
 * Copyright 2010-2020 JetBrains s.r.o. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package org.jetbrains.kotlin.backend.jvm.lower

import org.jetbrains.kotlin.backend.common.ScopeWithIr
import org.jetbrains.kotlin.backend.common.lower.SingleAbstractMethodLowering
import org.jetbrains.kotlin.backend.common.phaser.PhasePrerequisites
import org.jetbrains.kotlin.backend.jvm.JvmBackendContext
import org.jetbrains.kotlin.backend.jvm.JvmLoweredDeclarationOrigin
import org.jetbrains.kotlin.backend.jvm.ir.rawType
import org.jetbrains.kotlin.backend.jvm.ir.suspendFunctionOriginal
import org.jetbrains.kotlin.backend.jvm.isPublicAbi
import org.jetbrains.kotlin.config.LanguageFeature
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.UNDEFINED_OFFSET
import org.jetbrains.kotlin.ir.builders.declarations.IrFunctionBuilder
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.IrConstructorCall
import org.jetbrains.kotlin.ir.expressions.IrContainerExpression
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrTypeOperator
import org.jetbrains.kotlin.ir.expressions.IrTypeOperatorCall
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.getClass
import org.jetbrains.kotlin.ir.util.dump
import org.jetbrains.kotlin.ir.util.erasedUpperBound
import org.jetbrains.kotlin.ir.util.isInPublicInlineScope
import org.jetbrains.kotlin.ir.util.isOriginallyLocalDeclaration
import org.jetbrains.kotlin.ir.util.parentClassOrNull
import org.jetbrains.kotlin.load.java.JavaDescriptorVisibilities
import org.jetbrains.kotlin.utils.filterIsInstanceAnd

@PhasePrerequisites(
    // FunctionReferenceLowering produces optimized SAM wrappers.
    FunctionReferenceLowering::class,
)
internal class JvmSingleAbstractMethodLowering(context: JvmBackendContext) : SingleAbstractMethodLowering(context) {
    private val isJavaSamConversionWithEqualsHashCode =
        context.config.languageVersionSettings.supportsFeature(LanguageFeature.JavaSamConversionEqualsHashCode)

    private val specialAnnotations = context.specialAnnotationsProvider

    override val inInlineFunctionScope: Boolean
        get() = allScopes.any { (it.irElement as? IrDeclaration)?.isInPublicInlineScope == true }

    override fun getWrapperVisibility(expression: IrTypeOperatorCall, scopes: List<ScopeWithIr>) =
        if (inInlineFunctionScope) DescriptorVisibilities.PUBLIC else JavaDescriptorVisibilities.PACKAGE_VISIBILITY

    override fun getSuperTypeForWrapper(typeOperand: IrType): IrType =
        typeOperand.erasedUpperBound.rawType(specialAnnotations)

    override fun getWrappedFunctionType(klass: IrClass): IrType =
        klass.rawType(specialAnnotations)

    override fun getSuspendFunctionWithoutContinuation(function: IrSimpleFunction): IrSimpleFunction =
        function.suspendFunctionOriginal()

    // The constructor of a SAM wrapper is non-synthetic and should not have line numbers.
    // Otherwise the debugger will try to step into it.
    override fun IrFunctionBuilder.setConstructorSourceRange(createFor: IrElement) {
        startOffset = UNDEFINED_OFFSET
        endOffset = UNDEFINED_OFFSET
    }

    private val IrType.isKotlinFunInterface: Boolean
        get() = getClass()?.origin != IrDeclarationOrigin.IR_EXTERNAL_JAVA_DECLARATION_STUB

    override val IrType.needEqualsHashCodeMethods
        get() = isKotlinFunInterface || isJavaSamConversionWithEqualsHashCode

    override fun visitTypeOperator(expression: IrTypeOperatorCall): IrExpression {
        if (expression.operator == IrTypeOperator.SAM_CONVERSION) {
            checkSamConversionDoesNotWrapAnonymousFunction(expression)
        }
        return super.visitTypeOperator(expression)
    }

    /**
     * A SAM conversion of a lambda or function reference is lowered to one anonymous class
     * (or to an invokedynamic, which is not a class). If an implicit cast kept that reference
     * from being upgraded into the SAM type, [FunctionReferenceLowering] has already emitted
     * a function class and this lowering is about to emit a second `sam$` wrapper for the same
     * expression (KT-63510).
     */
    private fun checkSamConversionDoesNotWrapAnonymousFunction(expression: IrTypeOperatorCall) {
        val argument = expression.argument.unwrapImplicitCasts()
        if (argument !is IrContainerExpression) return
        val constructorCall = argument.statements.lastOrNull() as? IrConstructorCall ?: return
        val constructedClass = constructorCall.symbol.owner.parentClassOrNull ?: return
        if (constructedClass !in argument.statements) return
        if (constructedClass.origin != JvmLoweredDeclarationOrigin.LAMBDA_IMPL &&
            constructedClass.origin != JvmLoweredDeclarationOrigin.FUNCTION_REFERENCE_IMPL &&
            constructedClass.origin != JvmLoweredDeclarationOrigin.SUSPEND_LAMBDA
        ) {
            return
        }
        throw AssertionError(
            "SAM conversion would generate a second anonymous class on top of ${constructedClass.origin}. " +
                    "An unneeded implicit cast around a lambda or function reference makes the JVM backend " +
                    "generate both a function class and a SAM wrapper (KT-63510):\n" +
                    expression.dump()
        )
    }

    private tailrec fun IrExpression.unwrapImplicitCasts(): IrExpression =
        if (this is IrTypeOperatorCall && operator == IrTypeOperator.IMPLICIT_CAST) argument.unwrapImplicitCasts() else this

    override fun postprocessCreatedObjectProxy(klass: IrClass) {
        val fakeOverrideProperties = klass.declarations.filterIsInstanceAnd(IrProperty::isFakeOverride)
        klass.declarations.removeAll(fakeOverrideProperties)
        for (property in fakeOverrideProperties) {
            property.getter?.let(klass.declarations::add)
            property.setter?.let(klass.declarations::add)
        }

        if (klass.visibility != DescriptorVisibilities.LOCAL) {
            // Essentially, all SAM wrappers are local classes, but that visibility is lifted historically.
            klass.isOriginallyLocalDeclaration = true
        }
        if (inInlineFunctionScope) {
            klass.isPublicAbi = true
        }
    }
}
