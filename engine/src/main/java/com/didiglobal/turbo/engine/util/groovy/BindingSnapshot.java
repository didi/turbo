package com.didiglobal.turbo.engine.util.groovy;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Collection;
import java.util.ConcurrentModificationException;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 每次求值独立复制流程数据。按对象身份复用本轮副本，保留共享引用和循环结构。
 *
 * @author lucasZhangyu
 * @date 2026-12-17 17:49
 */
final class BindingSnapshot {

    private static final int MAX_HASH_DEPTH = 64;
    private static final Object FILLING = new Object();

    // 同一次求值复用已完成的副本，只有当前变量新增的容器需要填充或回滚。
    private final Map<Object, Object> copies = new IdentityHashMap<>();
    private final List<Object> sources = new ArrayList<>();
    // 由副本找到待复制的原始容器，供 Map 键和 Set 元素提前填充。
    private final Map<Object, Object> pending = new IdentityHashMap<>();

    /**
     * 按发现顺序填充本变量的所有容器。失败时只撤销本次新增的副本。
     *
     * @param value 非空的顶层变量
     * @return 完整副本，无法安全复制时返回 null
     */
    Object copyVariable(Object value) {
        try {
            Object result = copy(value);
            // 填充时发现的嵌套容器会追加到同一列表，无需递归遍历普通数据。
            for (int i = 0; i < sources.size(); i++) {
                fill(copies.get(sources.get(i)), 0);
            }
            return result;
        } catch (SecurityException | ConcurrentModificationException e) {
            sources.forEach(copies::remove);
            pending.clear();
            return null;
        } finally {
            sources.clear();
        }
    }

    /**
     * 标量直接复用，容器先登记空副本，遇到共享或循环引用时直接返回该副本。
     *
     * @param value 原始数据
     * @return 可绑定的标量或独立容器
     */
    private Object copy(Object value) {
        if (value == null || SandboxSecurityConfig.isScalar(value.getClass())) {
            return value;
        }
        Object existing = copies.get(value);
        if (existing != null) {
            return existing;
        }
        Object target;
        if (value.getClass().isArray()) {
            target = Array.newInstance(arrayComponent(value.getClass().getComponentType()), Array.getLength(value));
        } else if (!SandboxSecurityConfig.isSupportedContainer(value.getClass())) {
            throw new SecurityException("不支持的路由变量类型");
        } else if (value instanceof Map) {
            target = value instanceof JSONObject ? new JSONObject(true) : new LinkedHashMap<>();
        } else if (value instanceof Set) {
            target = new LinkedHashSet<>();
        } else {
            target = value instanceof JSONArray ? new JSONArray() : new ArrayList<>();
        }
        copies.put(value, target);
        sources.add(value);
        pending.put(target, value);
        return target;
    }

    /**
     * 逐项复制数据。只对需要计算哈希的键和元素提前填充，避免空副本参与去重。
     *
     * @param target 本轮生成的容器
     * @param depth  当前参与哈希计算的嵌套层数
     */
    @SuppressWarnings("unchecked")
    private void fill(Object target, int depth) {
        // 再次请求正在填充的容器，说明它会参与自身的哈希计算。
        Object source = pending.replace(target, FILLING);
        if (source == null) {
            return;
        }
        if (source == FILLING) {
            throw new SecurityException("容器不能参与自身的哈希计算");
        }
        if (source instanceof Map<?, ?> map) {
            copyMap(map, (Map<Object, Object>) target, depth);
        } else if (source instanceof Collection<?> collection) {
            Collection<Object> result = (Collection<Object>) target;
            for (Object element : collection) {
                Object item = copy(element);
                if (target instanceof Set) {
                    prepareHash(item, depth);
                }
                if (!result.add(item)) {
                    throw new SecurityException("复制后出现重复的 Set 元素");
                }
            }
        } else if (source instanceof Object[] elements) {
            for (int i = 0; i < elements.length; i++) {
                ((Object[]) target)[i] = copy(elements[i]);
            }
        } else {
            System.arraycopy(source, 0, target, 0, Array.getLength(source));
        }
        pending.remove(target);
    }

    /**
     * 复制键值对。原值可能为 null，必须在写入前判断键是否已存在。
     *
     * @param source 原始映射
     * @param target 本轮副本
     * @param depth  当前参与哈希计算的嵌套层数
     */
    private void copyMap(Map<?, ?> source, Map<Object, Object> target, int depth) {
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            Object key = copy(entry.getKey());
            if (source instanceof JSONObject && key != null && !(key instanceof String)) {
                throw new SecurityException("JSON 对象的键必须是字符串");
            }
            prepareHash(key, depth);
            if (target.containsKey(key)) {
                throw new SecurityException("复制后出现重复的 Map 键");
            }
            target.put(key, copy(entry.getValue()));
        }
    }

    /**
     * Map 和集合的哈希依赖内部数据。限制这条递归路径，拒绝循环或过深的键和 Set 元素。
     *
     * @param value 即将参与哈希计算的副本
     * @param depth 已经经过的容器层数
     */
    private void prepareHash(Object value, int depth) {
        if (!(value instanceof Map || value instanceof Collection)) {
            return;
        }
        if (depth >= MAX_HASH_DEPTH) {
            throw new SecurityException("容器的哈希嵌套过深");
        }
        fill(value, depth + 1);
        if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                prepareHash(entry.getKey(), depth + 1);
                prepareHash(entry.getValue(), depth + 1);
            }
        } else {
            for (Object item : (Collection<?>) value) {
                prepareHash(item, depth + 1);
            }
        }
    }

    /**
     * 保留数组维度及能容纳标准副本的组件类型，并逐项校验实际数据。
     *
     * @param type 原始数组的组件类型
     * @return 副本的组件类型
     */
    private Class<?> arrayComponent(Class<?> type) {
        if (type.isArray()) {
            return arrayComponent(type.getComponentType()).arrayType();
        }
        if (type.isPrimitive() || type == Object.class || type == Number.class || SandboxSecurityConfig.isScalar(type)
            || type == JSONObject.class || type == JSONArray.class || type == Collection.class) {
            return type;
        }
        if (!SandboxSecurityConfig.isSupportedContainer(type)) {
            throw new SecurityException("不支持的数组组件类型");
        }
        // 内层数组也要能存入外层，例如 List[][] 中的 LinkedList[] 复制为 ArrayList[]。
        Class<?> target = Map.class.isAssignableFrom(type) ? LinkedHashMap.class
            : Set.class.isAssignableFrom(type) ? LinkedHashSet.class : ArrayList.class;
        return type.isAssignableFrom(target) ? type : target;
    }
}
