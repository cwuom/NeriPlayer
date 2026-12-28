package moe.ouom.neriplayer.coverage;

import static org.junit.Assert.assertEquals;

import java.io.IOException;
import java.util.function.Consumer;
import org.jacoco.core.analysis.Analyzer;
import org.jacoco.core.analysis.CoverageBuilder;
import org.jacoco.core.analysis.IMethodCoverage;
import org.jacoco.core.data.ExecutionDataStore;
import org.junit.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** 照着编译器的产物写出方法，再让 JaCoCo 数分支：编译器自己加的不能算，手写的必须算 */
public class KotlinGeneratedBranchesTest {
    private static final String OWNER = "sample/Coroutine";
    private static final String RESULT_DESCRIPTOR = "(Ljava/lang/Object;)Ljava/lang/Object;";

    @Test
    public void aCoroutineCheckedBeforeTheSwitchHasNoBranchesOfItsOwn() throws IOException {
        assertEquals(1, complexity(code -> suspendingLambda(code, true, false)));
    }

    @Test
    public void aCoroutineCheckedInEveryStateHasNoBranchesOfItsOwn() throws IOException {
        assertEquals(1, complexity(code -> suspendingLambda(code, false, false)));
    }

    @Test
    public void aBranchWrittenInTheCoroutineStillCounts() throws IOException {
        assertEquals(2, complexity(code -> suspendingLambda(code, true, true)));
        assertEquals(2, complexity(code -> suspendingLambda(code, false, true)));
    }

    @Test
    public void aCoroutineThatNeverWaitsHasNoBranchesOfItsOwn() throws IOException {
        assertEquals(1, complexity(code -> lambdaWithoutSuspension(code, true)));
        assertEquals(1, complexity(code -> lambdaWithoutSuspension(code, false)));
    }

    @Test
    public void onlyTheListedCasesOfAnExhaustiveWhenCount() throws IOException {
        assertEquals(2, complexity(code -> exhaustiveWhen(code, KotlinGeneratedBranchesTest::newFallback)));
        assertEquals(2, complexity(code -> exhaustiveWhen(code, KotlinGeneratedBranchesTest::oldFallback)));
    }

    @Test
    public void aFallbackWrittenByHandStillCounts() throws IOException {
        assertEquals(3, complexity(code -> exhaustiveWhen(code, KotlinGeneratedBranchesTest::illegalState)));
    }

    private static void suspendingLambda(MethodVisitor code, boolean checkedBeforeSwitch, boolean ownBranch) {
        Label start = new Label();
        Label resumed = new Label();
        Label finished = new Label();
        Label unknown = new Label();
        suspendedMarker(code);
        code.visitVarInsn(Opcodes.ASTORE, 2);
        if (checkedBeforeSwitch) throwOnFailure(code);
        stateSwitch(code, unknown, start, resumed);
        code.visitLabel(start);
        if (!checkedBeforeSwitch) throwOnFailure(code);
        if (ownBranch) branchOnArgument(code);
        code.visitVarInsn(Opcodes.ALOAD, 0);
        code.visitMethodInsn(Opcodes.INVOKESTATIC, OWNER, "suspending", RESULT_DESCRIPTOR, false);
        code.visitInsn(Opcodes.DUP);
        code.visitVarInsn(Opcodes.ALOAD, 2);
        code.visitJumpInsn(Opcodes.IF_ACMPNE, finished);
        code.visitVarInsn(Opcodes.ALOAD, 2);
        code.visitInsn(Opcodes.ARETURN);
        code.visitLabel(resumed);
        if (!checkedBeforeSwitch) throwOnFailure(code);
        code.visitVarInsn(Opcodes.ALOAD, 1);
        code.visitLabel(finished);
        code.visitInsn(Opcodes.ARETURN);
        unknownState(code, unknown);
    }

    private static void lambdaWithoutSuspension(MethodVisitor code, boolean checkedBeforeSwitch) {
        Label start = new Label();
        Label unknown = new Label();
        suspendedMarker(code);
        code.visitInsn(Opcodes.POP);
        if (checkedBeforeSwitch) throwOnFailure(code);
        stateSwitch(code, unknown, start);
        code.visitLabel(start);
        if (!checkedBeforeSwitch) throwOnFailure(code);
        code.visitVarInsn(Opcodes.ALOAD, 1);
        code.visitInsn(Opcodes.ARETURN);
        unknownState(code, unknown);
    }

    private static void exhaustiveWhen(MethodVisitor code, Consumer<MethodVisitor> fallback) {
        Label first = new Label();
        Label second = new Label();
        Label none = new Label();
        code.visitVarInsn(Opcodes.ALOAD, 1);
        code.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Object", "hashCode", "()I", false);
        code.visitTableSwitchInsn(1, 2, none, first, second);
        code.visitLabel(first);
        code.visitVarInsn(Opcodes.ALOAD, 0);
        code.visitInsn(Opcodes.ARETURN);
        code.visitLabel(second);
        code.visitVarInsn(Opcodes.ALOAD, 1);
        code.visitInsn(Opcodes.ARETURN);
        code.visitLabel(none);
        fallback.accept(code);
        code.visitInsn(Opcodes.ATHROW);
    }

    private static void newFallback(MethodVisitor code) {
        code.visitVarInsn(Opcodes.ALOAD, 1);
        code.visitMethodInsn(Opcodes.INVOKESTATIC, "kotlin/internal/ThrowNoWhenBranchMatchedExceptionKt",
            "throwNoWhenBranchMatchedException", "(Ljava/lang/Object;)Ljava/lang/Void;", false);
        code.visitInsn(Opcodes.POP);
        newException(code, "kotlin/KotlinNothingValueException");
    }

    private static void oldFallback(MethodVisitor code) {
        newException(code, "kotlin/NoWhenBranchMatchedException");
    }

    private static void illegalState(MethodVisitor code) {
        newException(code, "java/lang/IllegalStateException");
    }

    private static void newException(MethodVisitor code, String type) {
        code.visitTypeInsn(Opcodes.NEW, type);
        code.visitInsn(Opcodes.DUP);
        code.visitMethodInsn(Opcodes.INVOKESPECIAL, type, "<init>", "()V", false);
    }

    private static void suspendedMarker(MethodVisitor code) {
        code.visitMethodInsn(Opcodes.INVOKESTATIC, "kotlin/coroutines/intrinsics/IntrinsicsKt",
            "getCOROUTINE_SUSPENDED", "()Ljava/lang/Object;", false);
    }

    private static void throwOnFailure(MethodVisitor code) {
        code.visitVarInsn(Opcodes.ALOAD, 1);
        code.visitMethodInsn(Opcodes.INVOKESTATIC, "kotlin/ResultKt", "throwOnFailure", "(Ljava/lang/Object;)V", false);
    }

    private static void stateSwitch(MethodVisitor code, Label unknown, Label... states) {
        code.visitVarInsn(Opcodes.ALOAD, 0);
        code.visitFieldInsn(Opcodes.GETFIELD, OWNER, "label", "I");
        code.visitTableSwitchInsn(0, states.length - 1, unknown, states);
    }

    private static void branchOnArgument(MethodVisitor code) {
        Label absent = new Label();
        code.visitVarInsn(Opcodes.ALOAD, 1);
        code.visitJumpInsn(Opcodes.IFNULL, absent);
        code.visitInsn(Opcodes.NOP);
        code.visitLabel(absent);
    }

    private static void unknownState(MethodVisitor code, Label unknown) {
        code.visitLabel(unknown);
        code.visitTypeInsn(Opcodes.NEW, "java/lang/IllegalStateException");
        code.visitInsn(Opcodes.DUP);
        code.visitLdcInsn("call to 'resume' before 'invoke' with coroutine");
        code.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/IllegalStateException", "<init>",
            "(Ljava/lang/String;)V", false);
        code.visitInsn(Opcodes.ATHROW);
    }

    private static int complexity(Consumer<MethodVisitor> body) throws IOException {
        // 旧的类文件版本不要求栈帧，这里只给 JaCoCo 分析，不会加载运行
        ClassWriter type = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        type.visit(Opcodes.V1_5, Opcodes.ACC_PUBLIC, OWNER, null, "java/lang/Object", null);
        type.visitAnnotation("Lkotlin/Metadata;", true).visitEnd();
        type.visitField(0, "label", "I", null, null).visitEnd();
        MethodVisitor code = type.visitMethod(Opcodes.ACC_PUBLIC, "invokeSuspend", RESULT_DESCRIPTOR, null, null);
        code.visitCode();
        Label line = new Label();
        code.visitLabel(line);
        code.visitLineNumber(1, line);
        body.accept(code);
        code.visitMaxs(0, 0);
        code.visitEnd();
        type.visitEnd();
        CoverageBuilder coverage = new CoverageBuilder();
        new Analyzer(new ExecutionDataStore(), coverage).analyzeClass(type.toByteArray(), OWNER);
        IMethodCoverage method = coverage.getClasses().iterator().next().getMethods().iterator().next();
        return method.getComplexityCounter().getTotalCount();
    }
}
