package com.didiglobal.turbo.engine.util.groovy;

import groovy.lang.Binding;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 校验绑定变量和嵌套容器中的实际对象类型。
 *
 * @author lucasZhangyu
 * @date 2026-12-15 15:26
 */
final class BindingSecurityValidator {

    private BindingSecurityValidator() {
    }

    /**
     * 按顶层变量隔离校验结果。未通过校验的对象不进入脚本，读取对应变量时才拒绝求值。
     *
     * @param variables 本轮流程变量
     * @return 只包含可信数据的独立绑定
     */
    static Binding createBinding(Map<String, Object> variables) {
        if (variables == null || variables.isEmpty()) {
            return new Binding();
        }
        Map<String, Object> allowed = new LinkedHashMap<>();
        Set<String> rejected = new HashSet<>();
        BindingSnapshot snapshot = null;
        for (Map.Entry<String, Object> entry : variables.entrySet()) {
            String name = entry.getKey();
            Object value = entry.getValue();
            if (value == null || SandboxSecurityConfig.isScalar(value.getClass())) {
                allowed.put(name, value);
                continue;
            }
            if (snapshot == null) {
                snapshot = new BindingSnapshot();
            }
            Object copy = snapshot.copyVariable(value);
            if (copy == null) {
                rejected.add(name);
            } else {
                allowed.put(name, copy);
            }
        }
        return createBinding(allowed, rejected);
    }

    /**
     * 创建本轮绑定，保留已传入但不能读取的变量名。
     *
     * @param allowed  通过校验的变量副本
     * @param rejected 本轮受限的变量名
     * @return 独立的脚本绑定
     */
    private static Binding createBinding(Map<String, Object> allowed, Set<String> rejected) {
        if (rejected.isEmpty()) {
            return new Binding(allowed);
        }
        return new Binding(allowed) {
            /**
             * 已传入的受限变量仍然存在，避免可选变量判断把它当成缺失值而选错分支。
             *
             * @param name 待判断的变量名
             * @return 本轮是否传入该变量
             */
            @Override
            public boolean hasVariable(String name) {
                return rejected.contains(name) || super.hasVariable(name);
            }

            /**
             * 拒绝读取受限变量，避免它被当作空值或脚本同名属性。
             *
             * @param name 脚本读取的变量名
             * @return 本轮绑定的变量值
             * @throws SecurityException 变量未通过类型校验
             */
            @Override
            public Object getVariable(String name) {
                if (rejected.contains(name)) {
                    throw new SecurityException("路由变量无法安全复制");
                }
                return super.getVariable(name);
            }

            /**
             * 存在受限变量时拒绝整体读取，避免脚本基于不完整的数据做判断。
             *
             * @return 绑定中的全部变量
             * @throws SecurityException 当前绑定包含受限变量
             */
            @Override
            public Map<String, Object> getVariables() {
                throw new SecurityException("路由变量无法安全复制");
            }
        };
    }
}
