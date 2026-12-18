package com.didiglobal.turbo.engine.util.groovy;

import org.codehaus.groovy.ast.AnnotatedNode;
import org.codehaus.groovy.ast.ClassCodeVisitorSupport;
import org.codehaus.groovy.ast.ClassNode;
import org.codehaus.groovy.classgen.GeneratorContext;
import org.codehaus.groovy.control.CompilePhase;
import org.codehaus.groovy.control.SourceUnit;
import org.codehaus.groovy.control.customizers.CompilationCustomizer;

/**
 * 在 Groovy 处理注解触发的编译转换前，拒绝路由条件中的注解和自定义类。
 *
 * @author lucasZhangyu
 * @date 2026-12-15 15:29
 */
final class ScriptSourceCustomizer extends CompilationCustomizer {

    /**
     * 在语法树生成后、语义分析前检查原始脚本。
     */
    ScriptSourceCustomizer() {
        super(CompilePhase.CONVERSION);
    }

    /**
     * 只允许编译器生成的脚本类，避免用户注解在方法黑名单检查之前参与编译。
     *
     * @param source    当前条件对应的源文件
     * @param context   Groovy 编译上下文
     * @param classNode 本轮生成的类节点
     * @throws SecurityException 源码声明了类或使用了注解
     */
    @Override
    public void call(SourceUnit source, GeneratorContext context, ClassNode classNode) {
        if (!classNode.isScript()) {
            throw new SecurityException("路由条件不允许声明类");
        }
        new ClassCodeVisitorSupport() {
            @Override
            protected SourceUnit getSourceUnit() {
                return source;
            }

            @Override
            public void visitAnnotations(AnnotatedNode node) {
                if (!node.getAnnotations().isEmpty()) {
                    throw new SecurityException("路由条件不允许使用注解");
                }
            }
        }.visitClass(classNode);
    }
}
