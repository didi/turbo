package com.didiglobal.turbo.engine.util;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.didiglobal.turbo.engine.common.ErrorEnum;
import com.didiglobal.turbo.engine.exception.ProcessException;
import com.didiglobal.turbo.engine.model.InstanceData;
import com.didiglobal.turbo.engine.util.impl.GroovyExpressionCalculator;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.google.common.collect.ImmutableSet;
import org.codehaus.groovy.control.CompilationFailedException;
import org.junit.Assert;
import org.junit.Test;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * 验证默认 Groovy 路由计算器的编译限制和变量绑定行为。
 *
 * @author lucasZhangyu
 * @date 2026-12-15 15:25
 */
public class GroovySandboxTest {

    private final GroovyExpressionCalculator calculator = new GroovyExpressionCalculator();

    /**
     * 带占位符和闭包的条件复用脚本类时，仍使用本轮订单数据。
     */
    @Test
    public void supportsWrappedCollectionPredicates() {
        String condition = "${order.get('items')[0].trim().equals('open') && order.items.any { it == 'paid' }}";
        Map<String, Object> paid = Collections.singletonMap("items", Arrays.asList(" open ", "paid"));
        Map<String, Object> unpaid = Collections.singletonMap("items", Arrays.asList(" open ", "pending"));
        Assert.assertTrue(calculator.calculate(condition, Collections.singletonMap("order", paid)));
        Assert.assertFalse(calculator.calculate(condition, Collections.singletonMap("order", unpaid)));
    }

    /**
     * 编译失败后重新编译，仍向调用方抛出 Groovy 原始异常。
     *
     * @throws Exception 出现非预期的求值异常
     */
    @Test
    public void retriesFailedCompilationWithoutWrappingExceptions() throws Exception {
        CompilationFailedException previous = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                GroovyUtil.execute("score >", Collections.emptyMap());
                Assert.fail("语法错误的条件应编译失败");
            } catch (CompilationFailedException failure) {
                Assert.assertNotSame(previous, failure);
                previous = failure;
            }
        }
        Assert.assertTrue(calculator.calculate("Math.abs(score) > 0", Collections.singletonMap("score", -1)));
    }

    /**
     * 条件只应因实际读取的非法变量失败，未命中的短路分支不影响路由。
     */
    @Test
    public void rejectsUnsupportedValuesOnlyWhenRead() {
        Map<String, Object> data = new HashMap<>();
        data.put("approved", true);
        data.put("extra", Collections.singletonMap("time", new Date(0L)));
        String condition = "approved || extra.time != null";
        Assert.assertTrue(calculator.calculate(condition, data));
        data.put("approved", false);
        assertRejected(condition, data);
        assertRejected("binding.variables.extra == null", data);
    }

    /**
     * 显式的空值、缺失变量和被拒绝的变量保持各自的语义。
     */
    @Test
    public void distinguishesNullFromMissingAndRejectedValues() {
        String condition = "value == null";
        Assert.assertTrue(calculator.calculate(condition, Collections.singletonMap("value", null)));
        assertRejected(condition, Collections.emptyMap());
        assertRejected(condition, Collections.singletonMap("value", new Date(0L)));

        Map<String, Object> data = new HashMap<>();
        data.put("value", null);
        data.put("extra", new Date(0L));
        Assert.assertTrue(calculator.calculate("binding.hasVariable('value')", data));
        Assert.assertFalse(calculator.calculate("binding.hasVariable('missing')", data));
        Assert.assertTrue(calculator.calculate("binding.hasVariable('extra')", data));
        assertRejected("binding.hasVariable('extra') && extra != null", data);
    }

    /**
     * 常用容器直接提交和经流程变量持久化后应得到相同的路由结果。
     */
    @Test
    public void supportsContainersBeforeAndAfterPersistence() {
        String paid = "order.status == 'paid'";
        assertRouteRoundTrip(new InstanceData("order", Map.of("status", "paid")), paid);
        assertRouteRoundTrip(new InstanceData("order", Map.of("status", "paid", "id", 1)), paid);
        assertRouteRoundTrip(new InstanceData("orders", List.of(Map.of("status", "paid"))),
            "orders[0].status == 'paid'");

        String hasEast = "tags.contains('east')";
        assertRouteRoundTrip(new InstanceData("tags", Set.of("east")), hasEast);
        assertRouteRoundTrip(new InstanceData("tags", Set.of("east", "west", "north")), hasEast);

        assertListRoute(new LinkedList<>(Arrays.asList("east", "west")));
        assertListRoute(ImmutableList.of("east"));
        assertListRoute(ImmutableList.of("east", "west"));
        assertListRoute(List.of("east"));
        assertListRoute(List.copyOf(Arrays.asList("east", "west", "north")));
        assertListRoute(Arrays.asList("east", "west").stream().toList());

        ImmutableList<String> tags = ImmutableList.of("east", "west", "north");
        assertRouteRoundTrip(new InstanceData("tags", "list", tags.subList(0, 2)),
            "tags.size() == 2 && tags.contains('east')");
        assertRouteRoundTrip(new InstanceData("tags", "list", tags.reverse()),
            "tags[0] == 'north' && tags.contains('east')");
    }

    /**
     * 验证常用集合实现和视图在直接提交与持久化读回后均能命中相同路由。
     */
    @Test
    public void supportsCollectionViewsBeforeAndAfterPersistence() {
        String paid = "order.status == 'paid'";
        Map<String, Object> order = ImmutableMap.of("status", "paid", "tags", ImmutableSet.of("east"));
        assertRouteRoundTrip(new InstanceData("order", order), paid);
        assertRouteRoundTrip(new InstanceData("order", new TreeMap<>(order)), paid);
        assertRouteRoundTrip(new InstanceData("order", new ConcurrentHashMap<>(order)), paid);

        List<String> tags = List.of("east", "west", "north");
        assertListRoute(new ArrayList<>(tags).subList(0, 2));
        assertListRoute(tags.subList(0, 2));
        assertListRoute(new CopyOnWriteArrayList<>(tags));
        assertRouteRoundTrip(new InstanceData("tags", tags.reversed()), "tags[0] == 'north'");
        String hasEast = "tags.contains('east')";
        assertRouteRoundTrip(new InstanceData("tags", new TreeSet<>(tags)), hasEast);
        assertRouteRoundTrip(new InstanceData("tags", new CopyOnWriteArraySet<>(tags)), hasEast);
        assertRouteRoundTrip(new InstanceData("tags", new HashMap<>(Map.of("east", 1)).keySet()), hasEast);
        assertRouteRoundTrip(new InstanceData("tags", Map.of("region", "east").values()), hasEast);

        ConcurrentHashMap<String, String> regions = new ConcurrentHashMap<>(Map.of("east", "east"));
        assertRouteRoundTrip(new InstanceData("tags", regions.keySet()), hasEast);
        assertRouteRoundTrip(new InstanceData("tags", regions.values()), hasEast);
        assertRouteRoundTrip(new InstanceData("order", Map.of("status", "paid", "regions", regions.keySet())), paid);
        CopyOnWriteArrayList<String> cities = new CopyOnWriteArrayList<>(tags);
        assertListRoute(cities.subList(0, 2));
        assertRouteRoundTrip(new InstanceData("tags", cities.reversed()), "tags[0] == 'north'");
        TreeMap<String, String> fields = new TreeMap<>(Map.of("id", "1", "status", "paid", "type", "order"));
        assertRouteRoundTrip(new InstanceData("order", fields.subMap("id", "type")), paid);
        assertRouteRoundTrip(new InstanceData("order", fields.descendingMap()), paid);
        assertRouteRoundTrip(new InstanceData("order", new LinkedHashMap<>(fields).reversed()), paid);
    }

    /**
     * 脚本对集合视图及嵌套数组的修改只在本轮生效，下一轮应重新读取业务数据。
     */
    @Test
    public void isolatesNestedContainersAndArrays() {
        Map<String, Integer> regions = new ConcurrentHashMap<>(Map.of("east", 1));
        List<String> tags = new ArrayList<>(List.of("open", "paid"));
        long[] ids = {42L};
        Object[] items = {ids, tags.subList(0, 1), regions.keySet(), null};
        Map<String, Object> order = new TreeMap<>(Map.of("items", items));
        Map<String, Object> data = Map.of("order", order);
        String condition = "order.items[0][0] = 9L; order.items[1].add('west'); order.items[2].clear(); "
            + "order.items[3] = 'new'; order.status = 'done'; order.items[0][0] == 9L && order.status == 'done'";
        Assert.assertTrue(calculator.calculate(condition, data));
        Assert.assertArrayEquals(new long[]{42L}, ids);
        Assert.assertEquals(List.of("open", "paid"), tags);
        Assert.assertEquals(Map.of("east", 1), regions);
        Assert.assertNull(items[3]);
        Assert.assertFalse(order.containsKey("status"));
        ids[0] = 77L;
        Assert.assertTrue(calculator.calculate("order.items[0][0] == 77L", data));
    }

    /**
     * 保留变量顺序、共享引用和循环结构，脚本新增的变量排在已有变量之后。
     */
    @Test
    public void preservesOrderAndReferencesInSnapshot() {
        String condition = "approvalBackup = 'pending'; binding.variables.values().first() == 'approved'";
        Assert.assertTrue(calculator.calculate(condition, Map.of("approvalPrimary", "approved")));
        List<Object> shared = new ArrayList<>();
        shared.add(shared);
        Assert.assertTrue(calculator.calculate("a.is(b) && a[0].is(a)", Map.of("a", shared, "b", shared)));
        Set<Map<String, String>> orders = new LinkedHashSet<>(List.of(Map.of("id", "1"), Map.of("id", "2")));
        Assert.assertTrue(calculator.calculate("orders.size() == 2 && orders.contains([id: '2'])",
            Map.of("orders", orders)));
    }

    /**
     * 两个不同的值视图复制后内容相同，不能静默合并 Set 元素或覆盖已有的空值。
     */
    @Test
    public void rejectsSnapshotCollisionsOnlyWhenRead() {
        Collection<Integer> east = Map.of("east", 3).values();
        Collection<Integer> west = Map.of("west", 3).values();
        Set<Collection<Integer>> teams = new LinkedHashSet<>(List.of(east, west));
        Map<Collection<Integer>, String> groups = new LinkedHashMap<>();
        groups.put(east, null);
        groups.put(west, "west");
        Map<String, Object> data = Map.of("approved", true, "order", Map.of("teams", teams), "groups", groups);
        Assert.assertTrue(calculator.calculate("approved", data));
        assertRejected("order.teams.size() == 2", data);
        assertRejected("groups.size() == 2", data);
    }

    /**
     * 只有参与哈希计算的容器才限制循环和嵌套层数。
     */
    @Test
    public void limitsNestingOnlyForHashedContainers() {
        List<Object> shared = new ArrayList<>();
        shared.add(shared);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("items", shared);
        data.put("teams", Collections.singleton(shared));
        data.put("groups", Collections.singletonMap(List.of(shared), "east"));
        Assert.assertTrue(calculator.calculate("items[0].is(items)", data));
        assertRejected("teams.size() == 1", data);
        assertRejected("groups.size() == 1", data);

        Object nested = "east";
        for (int i = 0; i < 64; i++) {
            nested = List.of(nested);
        }
        List<?> deeper = List.of(nested);
        Assert.assertTrue(calculator.calculate("teams.size() == 1", Map.of("teams", Collections.singleton(nested))));
        Assert.assertTrue(calculator.calculate("items.size() == 1", Map.of("items", deeper)));
        assertRejected("teams.size() == 1", Map.of("teams", Collections.singleton(deeper)));
    }

    /**
     * 持久化读回的 JSON 数据保留原有取值方法，修改副本不会影响原变量。
     */
    @Test
    public void isolatesJsonData() {
        JSONObject order = new JSONObject();
        JSONArray tags = new JSONArray();
        tags.add("east");
        order.put("tags", tags);
        Assert.assertTrue(calculator.calculate("order.getJSONArray('tags').add('west'); "
            + "order.getJSONArray('tags').getString(1) == 'west'", Map.of("order", order)));
        Assert.assertEquals(List.of("east"), tags);
    }

    /**
     * 数值在持久化后可能改变具体类型，订单其他字段也应保持可读。
     */
    @Test
    public void supportsNumbersAndArraysBeforeAndAfterPersistence() {
        String paid = "binding.hasVariable('order') && order.status == 'paid'";
        BigDecimal id = new BigDecimal("9223372036854775808");
        assertRouteRoundTrip(new InstanceData("order", Map.of("status", "paid", "id", id)), paid);
        assertRouteRoundTrip(new InstanceData("order", Map.of("status", "paid", "tier", (short) 1)), paid);
        assertRouteRoundTrip(new InstanceData("order", Map.of("status", "paid", "ids", new long[]{1L})), paid);
        assertRouteRoundTrip(new InstanceData("count", (byte) 1), "count == 1");
        assertRouteRoundTrip(new InstanceData("count", BigInteger.ONE), "count == 1");
        assertRouteRoundTrip(new InstanceData("code", 'A'), "code == 'A'");
        assertRouteRoundTrip(new InstanceData("flags", new boolean[]{true}), "flags[0]");
        List<Object> arrays = List.of(new long[]{1L}, new double[]{1.0},
            new Integer[]{1}, new Long[]{1L}, new Number[]{1});
        for (Object values : arrays) {
            assertRouteRoundTrip(new InstanceData("values", values), "values[0] == 1");
        }
        Collection<?>[] tags = {List.of("east")};
        assertRouteRoundTrip(new InstanceData("tags", tags), "tags[0].contains('east')");
        Map<?, ?>[] orders = {Map.of("status", "paid")};
        Assert.assertTrue(calculator.calculate("def paid = { Map[] rows -> rows[0].status == 'paid' }; paid(orders)",
            Map.of("orders", orders)));
        List<?>[][] regions = {new LinkedList<?>[]{new LinkedList<>(List.of("east"))}};
        assertRouteRoundTrip(new InstanceData("regions", regions), "regions[0][0].contains('east')");
    }

    /**
     * 仅兼容已知数据容器，业务自定义集合及受限元素仍不可读取。
     */
    @Test
    public void rejectsCustomCollectionsAndRestrictedElements() {
        List<String> custom = new ArrayList<>(List.of("east")) {
        };
        assertRejected("tags.contains('east')", Map.of("tags", custom));
        assertRejected("tags != null", Map.of("tags", new PriorityQueue<>(List.of("east"))));
        assertRejected("tags != null", Map.of("tags", new ArrayDeque<>(List.of("east"))));
        assertRejected("tags != null", Map.of("tags", Collections.checkedQueue(new ArrayDeque<>(), String.class)));
        assertRejected("tags != null", Map.of("tags", Collections.asLifoQueue(new ArrayDeque<>())));
        assertRejected("items != null", Map.of("items", new Date[0]));
        assertRejected("items != null", Map.of("items", new Object[]{new Date(0L)}));
        Map<String, Object> order = ImmutableMap.of("status", "paid", "tags", ImmutableSet.of(new Date(0L)));
        assertRejected("order.status == 'paid'", Map.of("order", order));

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("first", order);
        data.put("second", order);
        data.put("approved", true);
        Assert.assertTrue(calculator.calculate("approved", data));
        assertRejected("second.status == 'paid'", data);
    }

    /**
     * 检查列表的下标访问和成员判断。
     *
     * @param tags 业务标签，首个元素为 east
     */
    private void assertListRoute(List<String> tags) {
        assertRouteRoundTrip(new InstanceData("tags", "list", tags), "tags[0] == 'east' && tags.contains('east')");
    }

    /**
     * 通过引擎的序列化入口验证原始变量和读回的变量都能命中路由。
     *
     * @param variable  业务传入的流程变量
     * @param condition 预期命中的路由条件
     */
    private void assertRouteRoundTrip(InstanceData variable, String condition) {
        Map<String, InstanceData> values = Collections.singletonMap(variable.getKey(), variable);
        Assert.assertTrue(calculator.calculate(condition, InstanceDataUtil.parseInstanceDataMap(values)));
        String json = InstanceDataUtil.getInstanceDataListStr(values);
        Map<String, InstanceData> restored = InstanceDataUtil.getInstanceDataMap(json);
        Assert.assertTrue(calculator.calculate(condition, InstanceDataUtil.parseInstanceDataMap(restored)));
    }

    /**
     * 命中缓存后仍校验整个嵌套容器，包括条件没有直接读取的元素。
     */
    @Test
    public void validatesNestedValuesOnCacheHit() {
        Object[] items = {"open", Set.of("paid")};
        List<Object[]> batches = new LinkedList<>();
        batches.add(items);
        Map<String, Object> data = Collections.singletonMap("order", Map.of("batches", batches));
        String condition = "order.batches[0][0] == 'open'";
        Assert.assertTrue(calculator.calculate(condition, data));

        items[1] = Set.of(new Date(0L));
        assertRejected(condition, data);
    }

    /**
     * 允许同名变量和字符串，编译时仍应拒绝短路分支中的受限调用。
     */
    @Test
    public void checksMethodNamesBeforeDispatch() {
        Assert.assertTrue(calculator.calculate("execute == 'execute'", Collections.singletonMap("execute", "execute")));
        Assert.assertTrue(calculator.calculate("true || [].isEmpty()", Collections.emptyMap()));
        assertRejected("true || [].execute()", Collections.emptyMap());
        assertRejected("true || (task.&execute) != null", Collections.emptyMap());
        assertRejected("true || task.\"$operation\"()", Collections.emptyMap());
        assertRejected("true || order.getMethod('status')", Collections.emptyMap());
    }

    /**
     * 允许普通局部变量，禁止注解、自定义类和白名单外的构造调用。
     */
    @Test
    public void rejectsRestrictedDeclarationsAndConstructors() {
        Assert.assertTrue(calculator.calculate("def amount = 1; amount > 0", Collections.emptyMap()));
        assertRejected("@Deprecated def amount = 1; amount > 0", Collections.emptyMap());
        assertRejected("class Order {}\ntrue", Collections.emptyMap());
        assertRejected("true || new java.util.Date(0) == null", Collections.emptyMap());
    }

    /**
     * 合法脚本的非布尔结果仍按路由计算失败处理。
     */
    @Test
    public void rejectsNonBooleanRouteResult() {
        assertRejected("1 + 2", Collections.emptyMap());
    }

    /**
     * 确认计算器按既有错误协议报告失败，避免将异常当成路由未命中。
     *
     * @param condition 待拒绝的路由条件
     * @param data      本次求值绑定的变量
     */
    private void assertRejected(String condition, Map<String, Object> data) {
        try {
            calculator.calculate(condition, data);
            Assert.fail("预期路由条件被拒绝");
        } catch (ProcessException exception) {
            Assert.assertEquals(ErrorEnum.GROOVY_CALCULATE_FAILED.getErrNo(), exception.getErrNo());
        }
    }
}
