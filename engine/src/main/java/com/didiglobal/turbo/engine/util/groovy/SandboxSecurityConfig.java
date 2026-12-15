package com.didiglobal.turbo.engine.util.groovy;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.google.common.collect.ImmutableSet;
import org.codehaus.groovy.ast.expr.ClassExpression;
import org.codehaus.groovy.ast.expr.ConstantExpression;
import org.codehaus.groovy.ast.expr.ConstructorCallExpression;
import org.codehaus.groovy.ast.expr.Expression;
import org.codehaus.groovy.ast.expr.MethodCallExpression;
import org.codehaus.groovy.ast.expr.MethodPointerExpression;
import org.codehaus.groovy.ast.expr.StaticMethodCallExpression;
import org.codehaus.groovy.runtime.InvokerHelper;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * 管理路由条件的类白名单和全局方法名黑名单。
 *
 * @author lucasZhangyu
 * @date 2026-12-15 15:25
 */
final class SandboxSecurityConfig {

    private static final Set<Class<?>> ALLOWED_CLASSES = ImmutableSet.of(
        Object.class, String.class, Integer.class, Long.class, Double.class, Boolean.class, Float.class,
        Math.class, BigDecimal.class, System.class, InvokerHelper.class,
        Map.class, HashMap.class, LinkedHashMap.class, Set.class, HashSet.class, LinkedHashSet.class,
        List.class, ArrayList.class, Collections.class, String[].class, byte[].class, char[].class,
        int[].class, Object[].class, JSONArray.class, JSONObject.class);

    private static final Set<String> DISALLOWED_METHODS = ImmutableSet.of(
        "execute", "exit", "setProperties", "setProperty", "setSecurityManager", "setIn", "setOut",
        "setErr", "runFinalization", "gc", "getMethod", "getDeclaredMethod", "getMethods",
        "getDeclaredMethods", "getField", "getDeclaredField", "getFields", "getDeclaredFields",
        "getConstructor", "getDeclaredConstructor", "getConstructors", "getDeclaredConstructors",
        "newInstance", "forName", "invoke", "setAccessible");

    private static final Set<String> ALLOWED_CLASS_NAMES = ALLOWED_CLASSES.stream()
        .map(Class::getName).collect(ImmutableSet.toImmutableSet());

    // 只有不可变数据可直接复用。脚本的类白名单不决定哪些对象可以作为变量传入。
    private static final Set<Class<?>> SCALAR_TYPES = ImmutableSet.of(
        String.class, Boolean.class, Character.class, Byte.class, Short.class, Integer.class,
        Long.class, Float.class, Double.class, BigDecimal.class, BigInteger.class);

    private static final Set<Class<?>> MAP_TYPES = ImmutableSet.of(
        Map.class, HashMap.class, LinkedHashMap.class, TreeMap.class,
        Map.of().getClass(), Map.of("key", "value").getClass());

    private SandboxSecurityConfig() {
    }

    /**
     * 判断能否直接复用变量值，避免保留业务方的可变对象或自定义子类。
     *
     * @param type 实际数据类型
     * @return 是否为不可变标量
     */
    static boolean isScalar(Class<?> type) {
        return SCALAR_TYPES.contains(type);
    }

    /**
     * 仅从已知的数据容器读取元素。并发容器的键值视图、子列表和反转视图随所属容器处理。
     *
     * @param type 容器的运行时类型
     * @return 是否可以在引擎内复制该容器
     */
    static boolean isSupportedContainer(Class<?> type) {
        if (type == JSONObject.class || type == JSONArray.class || MAP_TYPES.contains(type)) {
            return true;
        }
        if (type.getModule() != Collection.class.getModule()) {
            return ImmutableList.class.isAssignableFrom(type) || ImmutableSet.class.isAssignableFrom(type)
                || ImmutableMap.class.isAssignableFrom(type);
        }
        Class<?> owner = type.getEnclosingClass();
        if (isConcurrentContainer(type) || isConcurrentContainer(owner)) {
            return Map.class.isAssignableFrom(type) || Collection.class.isAssignableFrom(type);
        }
        if (!type.getPackageName().equals("java.util")) {
            return false;
        }
        if (Map.class.isAssignableFrom(type)) {
            return owner == Collections.class || owner == TreeMap.class || owner == LinkedHashMap.class;
        }
        // values() 视图只实现 Collection，不能因此把任意队列也当成列表。
        return List.class.isAssignableFrom(type) || Set.class.isAssignableFrom(type)
            || (Collection.class.isAssignableFrom(type) && !Queue.class.isAssignableFrom(type) && owner != null
            && (Map.class.isAssignableFrom(owner) || owner == Collections.class));
    }

    /**
     * 判断并发集合本身或其视图的所属类是否受支持。
     *
     * @param type 集合类型或外部类
     * @return 是否为支持的并发容器
     */
    private static boolean isConcurrentContainer(Class<?> type) {
        return type == ConcurrentHashMap.class || type == CopyOnWriteArrayList.class
            || type == CopyOnWriteArraySet.class;
    }

    /**
     * 在编译时检查显式类引用、构造器和方法调用。普通字符串和变量名不参与方法匹配。
     *
     * @param expression Groovy 编译器正在访问的表达式节点
     * @return 当前节点是否符合类和方法限制
     */
    static boolean isExpressionAllowed(Expression expression) {
        if (expression instanceof ClassExpression || expression instanceof ConstructorCallExpression) {
            return ALLOWED_CLASS_NAMES.contains(expression.getType().getName());
        }
        if (expression instanceof StaticMethodCallExpression) {
            StaticMethodCallExpression call = (StaticMethodCallExpression) expression;
            return ALLOWED_CLASS_NAMES.contains(call.getOwnerType().getName()) && isMethodAllowed(call.getMethod());
        }
        if (expression instanceof MethodCallExpression) {
            return isMethodAllowed(((MethodCallExpression) expression).getMethodAsString());
        }
        if (expression instanceof MethodPointerExpression) {
            Expression name = ((MethodPointerExpression) expression).getMethodName();
            return name instanceof ConstantExpression && isMethodAllowed(name.getText());
        }
        return true;
    }

    /**
     * 拒绝黑名单方法和编译阶段无法确定名称的动态调用。
     *
     * @param name AST 解析出的目标方法名
     * @return 是否允许调用
     */
    private static boolean isMethodAllowed(String name) {
        return name != null && !DISALLOWED_METHODS.contains(name);
    }
}
