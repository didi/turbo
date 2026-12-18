package com.didiglobal.turbo.engine.util.groovy;

import com.google.common.base.Throwables;
import com.google.common.cache.CacheBuilder;
import com.google.common.cache.CacheLoader;
import com.google.common.cache.LoadingCache;
import com.google.common.collect.ImmutableSet;
import com.google.common.util.concurrent.ExecutionError;
import com.google.common.util.concurrent.UncheckedExecutionException;
import groovy.lang.GroovyCodeSource;
import groovy.lang.GroovyShell;
import groovy.lang.Script;
import org.codehaus.groovy.control.CompilerConfiguration;
import org.codehaus.groovy.control.customizers.SecureASTCustomizer;
import org.codehaus.groovy.runtime.InvokerHelper;

import java.util.Map;

/**
 * 使用统一的编译策略执行 Groovy 路由条件，每次调用独立绑定流程数据。
 *
 * @author lucasZhangyu
 * @date 2026-12-15 15:26
 */
public final class GroovySandboxExecutor {

    // 由 Guava 合并同一条件的并发编译，并清理失败的加载记录。
    private static final LoadingCache<String, Class<? extends Script>> SCRIPT_CLASSES = CacheBuilder.newBuilder()
        .maximumSize(1024)
        .build(CacheLoader.from(GroovySandboxExecutor::compile));

    private GroovySandboxExecutor() {
    }

    /**
     * 只复用编译后的脚本类，每次执行独立绑定本轮可用的流程变量。
     *
     * @param expression 路由条件正文
     * @param dataMap    本次流程变量
     * @return Groovy 脚本求值结果
     * @throws SecurityException                                      读取了不符合安全策略的变量
     * @throws org.codehaus.groovy.control.CompilationFailedException 编译失败或 AST 检查未通过
     */
    public static Object execute(String expression, Map<String, Object> dataMap) {
        Class<? extends Script> script = loadScript(expression);
        return InvokerHelper.createScript(script, BindingSecurityValidator.createBinding(dataMap)).run();
    }

    /**
     * 加载脚本类，保留 Groovy 原始编译异常类型，避免上层将其误判为缓存故障。
     *
     * @param expression 路由条件正文
     * @return 通过安全检查的脚本类
     * @throws org.codehaus.groovy.control.CompilationFailedException 编译失败或 AST 检查未通过
     */
    private static Class<? extends Script> loadScript(String expression) {
        try {
            return SCRIPT_CLASSES.getUnchecked(expression);
        } catch (UncheckedExecutionException | ExecutionError e) {
            Throwable cause = e.getCause();
            Throwables.throwIfUnchecked(cause);
            throw new IllegalStateException("加载路由脚本失败", cause);
        }
    }

    /**
     * 编译前关闭依赖下载，使用 Groovy 自带的 AST 遍历器检查类和方法名。
     *
     * @param expression 不包含流程数据的条件正文
     * @return 通过安全检查的脚本类
     * @throws org.codehaus.groovy.control.CompilationFailedException 条件语法错误或包含禁用操作
     */
    private static Class<? extends Script> compile(String expression) {
        CompilerConfiguration config = new CompilerConfiguration();
        config.setDisabledGlobalASTTransformations(ImmutableSet.of("groovy.grape.GrabAnnotationTransformation",
            "org.codehaus.groovy.ast.builder.AstBuilderTransformation"));
        SecureASTCustomizer security = new SecureASTCustomizer();
        security.setPackageAllowed(false);
        security.setMethodDefinitionAllowed(false);
        security.addExpressionCheckers(SandboxSecurityConfig::isExpressionAllowed);
        config.addCompilationCustomizers(new ScriptSourceCustomizer(), security);

        // 沿用每个新 GroovyShell 的首个脚本名和代码来源，只在绑定本轮变量后实例化脚本。
        GroovyCodeSource source = new GroovyCodeSource(expression, "Script1.groovy", GroovyShell.DEFAULT_CODE_BASE);
        Class<?> scriptClass = new GroovyShell(config).getClassLoader().parseClass(source, false);
        return scriptClass.asSubclass(Script.class);
    }
}
