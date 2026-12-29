import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.FindField;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.query.matchers.FieldMatcher;
import org.luckypray.dexkit.query.matchers.FieldsMatcher;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.query.matchers.MethodsMatcher;
import org.luckypray.dexkit.result.ClassData;
import org.luckypray.dexkit.result.FieldData;
import org.luckypray.dexkit.result.MethodData;
import org.luckypray.dexkit.result.UsingFieldData;

import java.io.File;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 微信签名静态反查器（CI 用，纯 JVM）。
 *
 * 查询规则与 app/src/main/java/.../core/SignatureAnalyzer.kt 保持一致：
 * 只覆盖「反查收敛到唯一答案」的项，多候选 / 反查不到的项保留基底值；
 * 只有核心项全部通过才允许 CI 提交，宁可不更新也不把能用的签名改坏。
 *
 * 用法：
 *   java -Djava.library.path=<libdexkit.so 所在目录> -cp dexkit.jar:WechatSigScan.java \
 *        WechatSigScan <wechat.apk> <base_signatures.json> <out.json> <version> [versionCode]
 */
public class WechatSigScan {

    /** --probe-only 诊断模式：打印全部候选后退出，不产出文件、不设门禁 */
    private static boolean probeOnlyMode = false;

    private static final String TAG_STORAGE = "MicroMsg.ConversationStorage";
    private static final String COL_UNREAD = "unReadCount";
    private static final String COL_UNREAD_MUTE = "unReadMuteCount";

    private static final Map<String, Set<String>> ACC = new LinkedHashMap<>();
    private static final Map<String, Object> FINDINGS = new LinkedHashMap<>();
    private static final List<String> APPLIED = new ArrayList<>();
    private static final List<String> KEPT = new ArrayList<>();
    private static final List<String> GATE_ERRORS = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        if (args.length < 4) {
            System.err.println("usage: WechatSigScan <apk> <base.json> <out.json> <version> [versionCode]");
            System.exit(2);
        }
        String apk = args[0];
        String basePath = args[1];
        String outPath = args[2];
        String version = args[3];
        String versionCode = args.length > 4 ? args[4] : "";

        probeOnlyMode = Arrays.asList(args).contains("--probe-only");
        System.loadLibrary("dexkit");

        Map<String, Object> base = Json.parseObject(new String(Files.readAllBytes(Paths.get(basePath)), StandardCharsets.UTF_8));
        Map<String, Object> baseClasses = obj(base.get("classes"));
        Map<String, Object> baseFields = obj(base.get("fields"));

        long t0 = System.currentTimeMillis();
        try (DexKitBridge bridge = DexKitBridge.create(apk)) {
            System.out.println("DexKit 打开 " + apk + " dexNum=" + bridge.getDexNum());
            probe(bridge);
        }
        System.out.println("静态反查耗时 " + (System.currentTimeMillis() - t0) + "ms");
        if (probeOnlyMode) {
            System.out.println("== PROBE-ONLY ==");
            for (Map.Entry<String, Set<String>> e : ACC.entrySet()) {
                List<String> v = new ArrayList<>(e.getValue());
                Collections.sort(v);
                if (v.size() > 15) v = v.subList(0, 15);
                System.out.println("  ACC " + e.getKey() + "(" + e.getValue().size() + ")=" + v);
            }
            for (Map.Entry<String, Object> e : FINDINGS.entrySet()) {
                System.out.println("  FIND " + e.getKey() + "=" + e.getValue());
            }
            return;
        }

        Map<String, Object> classes = new LinkedHashMap<>(baseClasses);
        Map<String, Object> fields = new LinkedHashMap<>(baseFields);
        merge(classes, fields);

        int rev = ((Number) base.getOrDefault("revision", 7)).intValue() + 1;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("wechatVersion", version);
        out.put("revision", rev);
        out.put("classes", classes);
        if (base.containsKey("_注释")) out.put("_注释", base.get("_注释"));
        out.put("methods", base.getOrDefault("methods", new LinkedHashMap<String, Object>()));
        if (base.containsKey("fields")) out.put("fields", fields);

        Map<String, Object> analysis = new LinkedHashMap<>();
        analysis.put("generatedAt", System.currentTimeMillis());
        analysis.put("generatedBy", "CI auto-signature (DexKit 2.3.0)");
        analysis.put("wechatVersion", version);
        analysis.put("versionCode", versionCode);
        analysis.put("apk", new File(apk).getName());
        analysis.put("applied", APPLIED);
        analysis.put("kept", KEPT);
        analysis.put("gateErrors", GATE_ERRORS);
        analysis.put("findings", FINDINGS);
        out.put("_analysis", analysis);

        String outJson = stringify(out, 2);
        Files.write(Paths.get(outPath), (outJson + "\n").getBytes(StandardCharsets.UTF_8));
        System.out.println("产出: version=" + version + " revision=" + rev +
                " applied=" + APPLIED.size() + " kept=" + KEPT.size() +
                " gateErrors=" + GATE_ERRORS.size());
        for (String e : GATE_ERRORS) System.out.println("  [GATE] " + e);
        System.out.println("  applied=" + APPLIED);
        System.out.println("  kept=" + KEPT);
        // 门禁失败时仍写出报告供排查，但由 workflow 决定是否提交
        System.exit(GATE_ERRORS.isEmpty() ? 0 : 3);
    }

    // ==========================================================================
    // DexKit 反查
    // ==========================================================================

    private static void add(String key, Collection<String> names) {
        if (names == null || names.isEmpty()) return;
        ACC.computeIfAbsent(key, k -> new LinkedHashSet<>()).addAll(names);
    }

    private static void probe(DexKitBridge bridge) {
        // ① 会话对象类 k4：含 field_username / field_talker / field_flag 的存储类
        Set<String> storageCandidates = new LinkedHashSet<>();
        for (String col : Arrays.asList("field_username", "field_talker", "field_flag")) {
            try {
                List<ClassData> hits = bridge.findClass(FindClass.create()
                        .searchPackages("com.tencent.mm.storage")
                        .matcher(ClassMatcher.create()
                                .fields(FieldsMatcher.create().add(FieldMatcher.create().name(col)))));
                for (ClassData c : hits) storageCandidates.add(c.getName());
            } catch (Throwable t) {
                System.out.println("  [warn] Storage 反查(" + col + "): " + t);
            }
        }
        add("Storage", storageCandidates);

        // ② 会话适配器（ListView）：getItem(int) 返回 com.tencent.mm.storage.*
        List<String> adapterByGetItem = new ArrayList<>();
        try {
            for (MethodData m : bridge.findMethod(FindMethod.create()
                    .searchPackages("com.tencent.mm")
                    .matcher(MethodMatcher.create().name("getItem").paramCount(1).paramTypes("int")))) {
                if (m.getReturnTypeName() != null && m.getReturnTypeName().startsWith("com.tencent.mm.storage")) {
                    adapterByGetItem.add(m.getDeclaredClassName());
                }
            }
        } catch (Throwable t) {
            System.out.println("  [warn] ConversationAdapter getItem: " + t);
        }
        add("ConversationAdapter", adapterByGetItem);

        // ②b 8.0.81 起 R8 把 getItem(int) 的返回类型擦除为 java.lang.Object，
        //     ② 的「返回 com.tencent.mm.storage.*」规则失效。改用方法体强证据：
        //     getItem(int) 内部读取/调用了会话对象类（① 已唯一收敛的 Storage），
        //     再与 ② 的 BaseAdapter + getView + getItem 候选取交集收敛。
        String storageCls = ACC.getOrDefault("Storage", Collections.emptySet()).size() == 1
                ? ACC.get("Storage").iterator().next() : null;
        try {
            Set<String> exact = new LinkedHashSet<>();
            Set<String> pkg = new LinkedHashSet<>();
            for (MethodData m : bridge.findMethod(FindMethod.create()
                    .searchPackages("com.tencent.mm")
                    .matcher(MethodMatcher.create().name("getItem").paramCount(1).paramTypes("int")))) {
                if (storageCls != null && mentionsStorage(m, storageCls)) exact.add(m.getDeclaredClassName());
                if (mentionsStorage(m, null)) pkg.add(m.getDeclaredClassName());
            }
            add("ConversationAdapterByBodyExact", exact);
            add("ConversationAdapterByBody", pkg);
        } catch (Throwable t) {
            System.out.println("  [warn] ConversationAdapterByBody: " + t);
        }

        // 兜底 A：BaseAdapter + getView + getItem
        try {
            add("ConversationAdapterFallback2", bridge.findClass(FindClass.create()
                    .searchPackages("com.tencent.mm")
                    .matcher(ClassMatcher.create()
                            .superClass("android.widget.BaseAdapter")
                            .methods(MethodsMatcher.create()
                                    .add(MethodMatcher.create().name("getView")
                                            .paramTypes("int", "android.view.View", "android.view.ViewGroup")
                                            .returnType("android.view.View"))
                                    .add(MethodMatcher.create().name("getItem").paramTypes("int")))))
                    .stream().map(ClassData::getName).toList());
        } catch (Throwable t) {
            System.out.println("  [warn] ConversationAdapterFallback2: " + t);
        }

        // 兜底 B：BaseAdapter + getView
        try {
            add("ConversationAdapterFallback", bridge.findClass(FindClass.create()
                    .searchPackages("com.tencent.mm")
                    .matcher(ClassMatcher.create()
                            .superClass("android.widget.BaseAdapter")
                            .methods(MethodsMatcher.create()
                                    .add(MethodMatcher.create().name("getView")
                                            .paramTypes("int", "android.view.View", "android.view.ViewGroup")
                                            .returnType("android.view.View")))))
                    .stream().map(ClassData::getName).toList());
        } catch (Throwable t) {
            System.out.println("  [warn] ConversationAdapterFallback: " + t);
        }

        // ③ 会话适配器（RecyclerView 分支）
        try {
            add("ConversationAdapterRv", bridge.findClass(FindClass.create()
                    .searchPackages("com.tencent.mm")
                    .matcher(ClassMatcher.create()
                            .superClass("androidx.recyclerview.widget.RecyclerView$Adapter")
                            .methods(MethodsMatcher.create()
                                    .add(MethodMatcher.create().name("getItemCount").returnType("int")))))
                    .stream().map(ClassData::getName).toList());
        } catch (Throwable t) {
            System.out.println("  [warn] ConversationAdapterRv: " + t);
        }

        // ④ 长按菜单宿主：onCreateContextMenu ∩ onItemLongClick（会话包）
        Set<String> menuHosts = new LinkedHashSet<>();
        Set<String> longClickHosts = new LinkedHashSet<>();
        try {
            for (ClassData c : bridge.findClass(FindClass.create()
                    .searchPackages("com.tencent.mm.ui.conversation")
                    .matcher(ClassMatcher.create().methods(MethodsMatcher.create()
                            .add(MethodMatcher.create().name("onCreateContextMenu")
                                    .paramTypes("android.view.ContextMenu", "android.view.View",
                                            "android.view.ContextMenu$ContextMenuInfo")))))) {
                menuHosts.add(c.getName());
            }
            for (ClassData c : bridge.findClass(FindClass.create()
                    .searchPackages("com.tencent.mm.ui.conversation")
                    .matcher(ClassMatcher.create().methods(MethodsMatcher.create()
                            .add(MethodMatcher.create().name("onItemLongClick")
                                    .paramTypes("android.widget.AdapterView", "android.view.View", "int", "long")
                                    .returnType("boolean")))))) {
                longClickHosts.add(c.getName());
            }
        } catch (Throwable t) {
            System.out.println("  [warn] ConversationMenuListener: " + t);
        }
        Set<String> intersection = new LinkedHashSet<>(menuHosts);
        intersection.retainAll(longClickHosts);
        add("ConversationMenuListener", intersection);
        // 诊断：适配器的其他候选量（供 probe-only 观察，不进门禁）
        add("_diag_menuHosts", menuHosts);
        add("_diag_longClickHosts", longClickHosts);
        add("ConversationMenuListenerWide", menuHosts);

        // ⑤ 菜单回调接口：onMMMenuItemSelected（先会话包，再全包）
        Set<String> cbConv = menuCallback(bridge, "com.tencent.mm.ui.conversation");
        add("ConversationMenuCallback", cbConv.isEmpty() ? menuCallback(bridge, "com.tencent.mm") : cbConv);

        // ⑥ 字段名：DB 列名不混淆，直接按名字反查并校验类型
        for (String col : Arrays.asList("field_username", "field_talker", "field_flag",
                "field_unReadCount", "field_unreadCount", "field_conRemark",
                "field_nickname", "field_nickName")) {
            try {
                for (FieldData f : bridge.findField(FindField.create()
                        .matcher(FieldMatcher.create().name(col)))) {
                    add("fieldRaw:" + col, Collections.singletonList(f.getName() + ":" + f.getTypeName()));
                }
            } catch (Throwable t) {
                System.out.println("  [warn] field " + col + ": " + t);
            }
        }

        // ⑥b 诊断：getItem 全量候选（不限制返回类型），看 R8 后到底是什么
        try {
            Set<String> getItemAll = new LinkedHashSet<>();
            for (MethodData m : bridge.findMethod(FindMethod.create()
                    .searchPackages("com.tencent.mm")
                    .matcher(MethodMatcher.create().name("getItem").paramCount(1).paramTypes("int")))) {
                getItemAll.add(m.getDeclaredClassName() + ":" + m.getReturnTypeName());
            }
            add("_diag_getItemAll", getItemAll);
        } catch (Throwable t) {
            System.out.println("  [warn] diag getItemAll: " + t);
        }
        // ⑥c 诊断：引用「会话存储类」getter 返回类型的类
        try {
            Set<String> refs = new LinkedHashSet<>();
            for (String sc : ACC.getOrDefault("Storage", Collections.emptySet())) {
                for (ClassData c : bridge.findClass(FindClass.create()
                        .searchPackages("com.tencent.mm")
                        .matcher(ClassMatcher.create().fields(FieldsMatcher.create()
                                .add(FieldMatcher.create().type(sc)))))) {
                    refs.add(c.getName());
                }
            }
            add("_diag_storageRefClasses", refs);
        } catch (Throwable t) {
            System.out.println("  [warn] diag storageRef: " + t);
        }

        // ⑥d 诊断：8.0.81 起 getItem(int) 返回类型被 R8 擦除为 Object，
        //     收集「方法体里真的用到了 com.tencent.mm.storage.*」的适配器类，
        //     以及菜单宿主 x3 与 BaseAdapter 候选之间的引用边，用来标定新的收敛规则。
        try {
            Set<String> baseAdapters = ACC.getOrDefault("ConversationAdapterFallback2", Collections.emptySet());
            Set<String> getItemAll = new LinkedHashSet<>();
            Set<String> getItemUsesStorage = new LinkedHashSet<>();
            Set<String> getViewUsesStorage = new LinkedHashSet<>();
            for (MethodData m : bridge.findMethod(FindMethod.create()
                    .searchPackages("com.tencent.mm")
                    .matcher(MethodMatcher.create().name("getItem").paramCount(1).paramTypes("int")))) {
                String cn = m.getDeclaredClassName();
                getItemAll.add(cn);
                if (mentionsStorage(m, null)) getItemUsesStorage.add(cn);
            }
            for (MethodData m : bridge.findMethod(FindMethod.create()
                    .searchPackages("com.tencent.mm")
                    .matcher(MethodMatcher.create().name("getView")
                            .paramTypes("int", "android.view.View", "android.view.ViewGroup")
                            .returnType("android.view.View")))) {
                if (baseAdapters.contains(m.getDeclaredClassName()) && mentionsStorage(m, null)) {
                    getViewUsesStorage.add(m.getDeclaredClassName());
                }
            }
            add("_diag_getItemUsesStorage", getItemUsesStorage);
            add("_diag_getViewUsesStorage", getViewUsesStorage);
            add("_diag_baseAdapterInConvPkg", baseAdapters.stream()
                    .filter(n -> n.startsWith("com.tencent.mm.ui.conversation") || n.startsWith("com.tencent.mm.view"))
                    .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new)));

            // 菜单宿主（x3 等）到 BaseAdapter 候选的引用边
            Set<String> menuRefsAdapter = new LinkedHashSet<>();
            Set<String> menuInvokesAdapter = new LinkedHashSet<>();
            for (String host : ACC.getOrDefault("ConversationMenuListener", Collections.emptySet())) {
                for (ClassData c : bridge.findClass(FindClass.create()
                        .searchPackages("com.tencent.mm.ui.conversation")
                        .matcher(ClassMatcher.create().className(host)))) {
                    for (FieldData f : safe(c.getFields())) {
                        if (baseAdapters.contains(f.getTypeName())) menuRefsAdapter.add(f.getTypeName());
                    }
                    for (MethodData m : safe(c.getMethods())) {
                        for (MethodData inv : safe(m.getInvokes())) {
                            if (baseAdapters.contains(inv.getDeclaredClassName())) {
                                menuInvokesAdapter.add(inv.getDeclaredClassName());
                            }
                        }
                    }
                }
            }
            add("_diag_menuRefsAdapter", menuRefsAdapter);
            add("_diag_menuInvokesAdapter", menuInvokesAdapter);

            // 稳定宿主 ConversationListView 是否存在
            add("_diag_convListView", bridge.findClass(FindClass.create()
                    .searchPackages("com.tencent.mm.ui.conversation")
                    .matcher(ClassMatcher.create()
                            .className("com.tencent.mm.ui.conversation.ConversationListView")))
                    .stream().map(ClassData::getName).collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new)));
        } catch (Throwable t) {
            System.out.println("  [warn] diag adapter edges: " + t);
        }

        // ⑦ 记录 MarkRead 自适应链路的静态线索（仅诊断，不写进 classes）
        try {
            Set<String> storageClasses = new LinkedHashSet<>();
            for (ClassData c : bridge.findClass(FindClass.create()
                    .searchPackages("com.tencent.mm")
                    .matcher(ClassMatcher.create().usingStrings(TAG_STORAGE)))) {
                storageClasses.add(c.getName());
            }
            if (!storageClasses.isEmpty()) {
                String joined = String.join(",", storageClasses);
                add("markReadStorage", Collections.singletonList(joined));
                for (MethodData m : bridge.findMethod(FindMethod.create()
                        .searchPackages("com.tencent.mm")
                        .matcher(MethodMatcher.create().paramCount(1).paramTypes("java.lang.String")
                                .returnType("boolean")
                                .usingStrings(COL_UNREAD, COL_UNREAD_MUTE)))) {
                    if (storageClasses.contains(m.getDeclaredClassName())) {
                        add("markReadMethod", Collections.singletonList(
                                m.getDeclaredClassName() + "." + m.getName() + "(String)"));
                    }
                }
            }
        } catch (Throwable t) {
            System.out.println("  [warn] MarkRead 线索: " + t);
        }
    }

    /**
     * 方法体是否引用了会话存储包。[exact] 非空时要求精确等于该会话对象类
     * （或其内部类），用于排除联系人/聊天消息等其它 storage 类造成的误命中。
     */
    private static boolean mentionsStorage(MethodData m, String exact) {
        java.util.function.Predicate<String> hit = t -> t != null && (exact != null
                ? (t.equals(exact) || t.startsWith(exact + "$"))
                : t.startsWith("com.tencent.mm.storage"));
        try {
            for (UsingFieldData uf : safe(m.getUsingFields())) {
                if (hit.test(uf.getField().getTypeName())) return true;
            }
        } catch (Throwable ignored) { }
        try {
            for (MethodData inv : safe(m.getInvokes())) {
                if (hit.test(inv.getDeclaredClassName()) || hit.test(inv.getReturnTypeName())) return true;
            }
        } catch (Throwable ignored) { }
        return false;
    }

    private static <T> List<T> safe(List<T> src) {
        return src == null ? Collections.emptyList() : src;
    }

    private static Set<String> menuCallback(DexKitBridge bridge, String pkg) {
        Set<String> out = new LinkedHashSet<>();
        for (String[] ps : Arrays.asList(
                new String[]{"android.view.MenuItem", "int"},
                new String[]{"int", "android.view.MenuItem"})) {
            try {
                for (MethodData m : bridge.findMethod(FindMethod.create()
                        .searchPackages(pkg)
                        .matcher(MethodMatcher.create().name("onMMMenuItemSelected").paramTypes(ps)))) {
                    out.add(m.getDeclaredClassName());
                }
            } catch (Throwable t) {
                System.out.println("  [warn] menuCallback(" + pkg + "): " + t);
            }
        }
        return out;
    }

    // ==========================================================================
    // 汇总 + 合并
    // ==========================================================================

    /** 候选收敛：唯一 -> OK；多候选 -> AMBIGUOUS；空 -> MISSING */
    private static String pick(String key, String label) {
        List<String> c = new ArrayList<>(ACC.getOrDefault(key, Collections.emptySet()));
        String level = c.size() == 1 ? "OK" : (c.isEmpty() ? "MISSING" : "AMBIGUOUS");
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("label", label);
        f.put("level", level);
        f.put("value", c.size() == 1 ? c.get(0) : "");
        f.put("candidates", c.size() > 20 ? c.subList(0, 20) : c);
        FINDINGS.put(key, f);
        return c.size() == 1 ? c.get(0) : null;
    }

    private static void merge(Map<String, Object> classes, Map<String, Object> fields) {
        // 核心类：唯一候选才覆盖基底（基底缺失或候选一致时直接采纳；
        // 基底有不同值时，只有 CI 静态唯一收敛才覆盖 —— 与手机端保守规则不同，
        // 因为 CI 的任务正是跟进新版本混淆名）。
        String storage = pick("Storage", "会话对象类");
        String adapter = resolveAdapter();
        String menu = pick("ConversationMenuListener", "长按菜单宿主");
        String rv = pick("ConversationAdapterRv", "会话适配器(RecyclerView)");

        applyClass(classes, "Storage", storage, "com.tencent.mm.storage");
        applyClass(classes, "ConversationAdapter", adapter, "com.tencent.mm");
        applyClass(classes, "ConversationMenuListener", menu, "com.tencent.mm.ui.conversation");
        if (rv != null) applyClass(classes, "ConversationAdapterRv", rv, "com.tencent.mm.view.recyclerview");

        // 门禁：核心类必须收敛到唯一且合法
        gate(storage != null && storage.startsWith("com.tencent.mm.storage."),
                "Storage 未唯一收敛: " + ACC.getOrDefault("Storage", Collections.emptySet()));
        gate(adapter != null, "ConversationAdapter 未唯一收敛: " + FINDINGS.get("ConversationAdapter") +
                " exact=" + ACC.getOrDefault("ConversationAdapterByBodyExact", Collections.emptySet()) +
                " convBody=" + ACC.getOrDefault("ConversationAdapterByBody", Collections.emptySet()).stream()
                        .filter(n -> n.startsWith("com.tencent.mm.ui.conversation")).collect(java.util.stream.Collectors.toList()));
        gate(menu != null && menu.startsWith("com.tencent.mm"),
                "ConversationMenuListener 未唯一收敛: " + ACC.getOrDefault("ConversationMenuListener", Collections.emptySet()));

        // 字段：按 DB 列名 + 期望类型挑唯一命中
        Map<String, String> fieldTable = new LinkedHashMap<>();
        for (String raw : ACC.getOrDefault("fieldRaw:field_username", Collections.emptySet())) fieldTable.putAll(parseRaw(raw));
        for (String raw : ACC.getOrDefault("fieldRaw:field_talker", Collections.emptySet())) fieldTable.putAll(parseRaw(raw));
        for (String raw : ACC.getOrDefault("fieldRaw:field_flag", Collections.emptySet())) fieldTable.putAll(parseRaw(raw));
        for (String raw : ACC.getOrDefault("fieldRaw:field_unReadCount", Collections.emptySet())) fieldTable.putAll(parseRaw(raw));
        for (String raw : ACC.getOrDefault("fieldRaw:field_unreadCount", Collections.emptySet())) fieldTable.putAll(parseRaw(raw));
        for (String raw : ACC.getOrDefault("fieldRaw:field_conRemark", Collections.emptySet())) fieldTable.putAll(parseRaw(raw));
        for (String raw : ACC.getOrDefault("fieldRaw:field_nickname", Collections.emptySet())) fieldTable.putAll(parseRaw(raw));
        for (String raw : ACC.getOrDefault("fieldRaw:field_nickName", Collections.emptySet())) fieldTable.putAll(parseRaw(raw));

        applyField(fields, "username", probeField(fieldTable,
                Arrays.asList("field_username", "field_talker"), "java.lang.String", Arrays.asList("username", "talker")));
        applyField(fields, "flag", probeField(fieldTable,
                Collections.singletonList("field_flag"), "long", Collections.singletonList("flag")));
        applyField(fields, "unread", probeField(fieldTable,
                Arrays.asList("field_unReadCount", "field_unreadCount"), "int", Collections.singletonList("unread")));
        applyField(fields, "remark", probeField(fieldTable,
                Collections.singletonList("field_conRemark"), "java.lang.String", Collections.singletonList("remark")));
        applyField(fields, "nickname", probeField(fieldTable,
                Arrays.asList("field_nickname", "field_nickName"), "java.lang.String", Arrays.asList("nickname", "nick")));

        gate(fields.containsKey("username") && fields.containsKey("flag") && fields.containsKey("unread"),
                "核心字段 username/flag/unread 未全部反查成功: " + fieldTable.keySet());

        // MarkRead 线索写入诊断报告
        Map<String, Object> mr = new LinkedHashMap<>();
        mr.put("storageClasses", ACC.getOrDefault("markReadStorage", Collections.emptySet()));
        mr.put("markReadMethods", ACC.getOrDefault("markReadMethod", Collections.emptySet()));
        FINDINGS.put("_markReadHint", mr);
    }

    private static String resolveAdapter() {
        List<String> a = new ArrayList<>(ACC.getOrDefault("ConversationAdapter", Collections.emptySet()));
        List<String> b = new ArrayList<>(ACC.getOrDefault("ConversationAdapterFallback2", Collections.emptySet()));
        List<String> c = new ArrayList<>(ACC.getOrDefault("ConversationAdapterFallback", Collections.emptySet()));
        Set<String> baseSet = new LinkedHashSet<>(b);
        // 8.0.81 强证据：getItem(int) 方法体引用会话对象类（精确）∩ BaseAdapter+getView+getItem
        List<String> exact = new ArrayList<>(ACC.getOrDefault("ConversationAdapterByBodyExact", Collections.emptySet()));
        exact.retainAll(baseSet);
        // 次强证据：方法体引用 storage 包 ∩ BaseAdapter ∩ 会话包
        List<String> body = new ArrayList<>(ACC.getOrDefault("ConversationAdapterByBody", Collections.emptySet()));
        body.retainAll(baseSet);
        body.removeIf(n -> !n.startsWith("com.tencent.mm.ui.conversation"));

        Map<String, Object> f = new LinkedHashMap<>();
        f.put("label", "会话适配器(ListView)");
        f.put("candidates", a.isEmpty() ? exact.isEmpty() ? body.isEmpty() ? b.isEmpty() ? c : b : body : exact : a);
        String choice = null;
        if (a.size() == 1) {
            choice = a.get(0);
            f.put("evidence", "getItem(int) -> com.tencent.mm.storage.*");
        } else if (exact.size() == 1) {
            choice = exact.get(0);
            f.put("evidence", "getItem(int) 方法体引用会话对象类 ∩ BaseAdapter+getView+getItem");
        } else if (body.size() == 1) {
            choice = body.get(0);
            f.put("evidence", "getItem(int) 方法体引用 storage 包 ∩ BaseAdapter ∩ 会话包");
        } else if (b.size() == 1) {
            choice = b.get(0);
            f.put("evidence", "BaseAdapter + getView + getItem");
        } else {
            f.put("evidence", "多候选或缺失");
        }
        f.put("level", choice != null ? "OK" : (a.isEmpty() && exact.isEmpty() && body.isEmpty() && b.isEmpty() ? "MISSING" : "AMBIGUOUS"));
        f.put("value", choice == null ? "" : choice);
        FINDINGS.put("ConversationAdapter", f);
        return choice;
    }

    private static void applyClass(Map<String, Object> classes, String key, String value, String pkgPrefix) {
        if (value == null || value.isBlank()) return;
        if (!value.replace('/', '.').startsWith(pkgPrefix)) {
            gate(false, key + " 落在预期包之外: " + value);
            return;
        }
        Object old = classes.get(key);
        if (old == null || old.toString().isBlank()) {
            classes.put(key, value);
            APPLIED.add(key + "(补齐)");
        } else if (old.toString().equals(value)) {
            APPLIED.add(key + "(确认)");
        } else {
            classes.put(key, value);
            APPLIED.add(key + "(" + old + " -> " + value + ")");
        }
    }

    private static void applyField(Map<String, Object> fields, String key, String value) {
        if (value == null || value.isBlank()) return;
        Object old = fields.get(key);
        if (old == null || old.toString().isBlank()) {
            fields.put(key, value);
            APPLIED.add("field:" + key + "(补齐)");
        } else if (old.toString().equals(value)) {
            APPLIED.add("field:" + key + "(确认)");
        } else {
            fields.put(key, value);
            APPLIED.add("field:" + key + "(" + old + " -> " + value + ")");
        }
    }

    private static String probeField(Map<String, String> table, List<String> names, String type, List<String> keywords) {
        for (Map.Entry<String, String> e : table.entrySet()) {
            if (names.contains(e.getKey()) && (e.getValue().equals(type) || e.getValue().equals(shortType(type)))) {
                return e.getKey();
            }
        }
        for (Map.Entry<String, String> e : table.entrySet()) {
            String n = e.getKey().toLowerCase();
            if ((e.getValue().equals(type) || e.getValue().equals(shortType(type))) &&
                    keywords.stream().anyMatch(n::contains)) {
                return e.getKey();
            }
        }
        return null;
    }

    private static String shortType(String t) {
        switch (t) {
            case "java.lang.String": return "Ljava/lang/String;";
            case "long": return "J";
            case "int": return "I";
            default: return t;
        }
    }

    private static Map<String, String> parseRaw(String raw) {
        Map<String, String> out = new LinkedHashMap<>();
        int i = raw.indexOf(':');
        if (i > 0) out.put(raw.substring(0, i), raw.substring(i + 1));
        return out;
    }

    private static void gate(boolean ok, String message) {
        if (!ok) GATE_ERRORS.add(message);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> obj(Object o) {
        return o instanceof Map ? (Map<String, Object>) o : new LinkedHashMap<>();
    }

    // ==========================================================================
    // 轻量 JSON 解析器 / 序列化器（保持键顺序，零外部依赖）
    // ==========================================================================

    static final class Json {
        private final String s;
        private int i;

        private Json(String s) { this.s = s; }

        static Map<String, Object> parseObject(String s) {
            Json p = new Json(s);
            p.ws();
            Object o = p.value();
            if (!(o instanceof Map)) throw new IllegalArgumentException("root is not an object");
            return (Map<String, Object>) o;
        }

        @SuppressWarnings("unchecked")
        private Object value() {
            ws();
            char c = peek();
            if (c == '{') {
                Map<String, Object> m = new LinkedHashMap<>();
                i++; ws();
                if (peek() == '}') { i++; return m; }
                while (true) {
                    ws();
                    String k = string();
                    ws(); expect(':');
                    m.put(k, value());
                    ws();
                    if (peek() == ',') { i++; continue; }
                    expect('}');
                    return m;
                }
            }
            if (c == '[') {
                List<Object> a = new ArrayList<>();
                i++; ws();
                if (peek() == ']') { i++; return a; }
                while (true) {
                    a.add(value());
                    ws();
                    if (peek() == ',') { i++; continue; }
                    expect(']');
                    return a;
                }
            }
            if (c == '"') return string();
            if (s.startsWith("true", i)) { i += 4; return Boolean.TRUE; }
            if (s.startsWith("false", i)) { i += 5; return Boolean.FALSE; }
            if (s.startsWith("null", i)) { i += 4; return null; }
            int st = i;
            while (i < s.length() && "-+.eE0123456789".indexOf(s.charAt(i)) >= 0) i++;
            String num = s.substring(st, i);
            if (num.isEmpty()) throw new IllegalArgumentException("bad value at " + i);
            if (num.contains(".") || num.contains("e") || num.contains("E")) return Double.parseDouble(num);
            return Long.parseLong(num);
        }

        private String string() {
            expect('"');
            StringBuilder b = new StringBuilder();
            while (i < s.length()) {
                char c = s.charAt(i++);
                if (c == '"') return b.toString();
                if (c != '\\') { b.append(c); continue; }
                char e = s.charAt(i++);
                switch (e) {
                    case '"': b.append('"'); break;
                    case '\\': b.append('\\'); break;
                    case '/': b.append('/'); break;
                    case 'b': b.append('\b'); break;
                    case 'f': b.append('\f'); break;
                    case 'n': b.append('\n'); break;
                    case 'r': b.append('\r'); break;
                    case 't': b.append('\t'); break;
                    case 'u':
                        b.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                        i += 4;
                        break;
                    default: throw new IllegalArgumentException("bad escape \\" + e);
                }
            }
            throw new IllegalArgumentException("unterminated string");
        }

        private char peek() {
            if (i >= s.length()) throw new IllegalArgumentException("unexpected EOF");
            return s.charAt(i);
        }

        private void expect(char c) {
            if (peek() != c) throw new IllegalArgumentException("expected '" + c + "' at " + i + ", got '" + peek() + "'");
            i++;
        }

        private void ws() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        }
    }

    static String stringify(Object o, int indent) {
        StringBuilder b = new StringBuilder();
        write(b, o, indent, 0);
        return b.toString();
    }

    @SuppressWarnings("unchecked")
    private static void write(StringBuilder b, Object o, int indent, int depth) {
        if (o == null) { b.append("null"); return; }
        if (o instanceof String) { writeString(b, (String) o); return; }
        if (o instanceof Number || o instanceof Boolean) { b.append(o); return; }
        String pad = " ".repeat(indent * (depth + 1));
        String closePad = " ".repeat(indent * depth);
        if (o instanceof Map) {
            Map<String, Object> m = (Map<String, Object>) o;
            if (m.isEmpty()) { b.append("{}"); return; }
            b.append("{\n");
            int n = 0;
            for (Map.Entry<String, Object> e : m.entrySet()) {
                b.append(pad);
                writeString(b, e.getKey());
                b.append(": ");
                write(b, e.getValue(), indent, depth + 1);
                if (++n < m.size()) b.append(',');
                b.append('\n');
            }
            b.append(closePad).append('}');
            return;
        }
        if (o instanceof Iterable) {
            List<Object> list = new ArrayList<>();
            for (Object x : (Iterable<?>) o) list.add(x);
            if (list.isEmpty()) { b.append("[]"); return; }
            b.append("[\n");
            for (int k = 0; k < list.size(); k++) {
                b.append(pad);
                write(b, list.get(k), indent, depth + 1);
                if (k + 1 < list.size()) b.append(',');
                b.append('\n');
            }
            b.append(closePad).append(']');
            return;
        }
        writeString(b, String.valueOf(o));
    }

    private static void writeString(StringBuilder b, String s) {
        b.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        b.append('"');
    }
}
