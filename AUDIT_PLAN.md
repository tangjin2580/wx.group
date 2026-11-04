# wxgroup-reborn 代码审计与优化计划

## 一、关键问题（会导致崩溃 / 功能失效）

###  1. **API 兼容性错误** - 优先级：P0（阻塞）
- `Process.waitFor(long, TimeUnit)` requires API 26, minSdk=24
  - GroupStore.kt:442
  - SignatureAnalyzer.kt:176
  - WeChatKiller.kt:39
- `Method.getName()` requires API 26 
  - ConversationGroupHook.kt:583
  - MenuHooks.kt:57
- `windowLightNavigationBar` requires API 27
  - themes.xml:38, values-night/themes.xml:10

### 2. **权限缺失** - 优先级：P0
- `KILL_BACKGROUND_PROCESSES` permission missing (WeChatKiller.kt:39)

### 3. **DexKit 性能问题** - 优先级：P1
- 重复创建 DexKitBridge (AdaptiveResolve.kt:175)
- 非唯一结果查询 (SignatureAnalyzer.kt:220, 426)

## 二、性能优化（影响流畅度）

### 1. **热路径优化** - 优先级：P1
- `sortedGroups()` 每帧调用，stamp检查已优化，但仍需验证
- `checkAutoRefresh()` 高频调用，WeakReference 分配已优化
- synchronized 块覆盖范围检查

### 2. **内存优化** - 优先级：P2
- 缓存策略：groupCache 限制 8 项，合理
- 日志计数器防刷屏，合理
- WeakHashMap/WeakReference 使用正确

### 3. **文件IO优化** - 优先级：P1  
- atomicWriteText 兜底方案正确
- makeWorldReadable 改用 Os.chmod（已优化，正确）
- stamp机制避免无效读取（已优化，正确）

## 三、代码质量（可维护性）

### 1. **Lint warnings** - 优先级：P2
- 未使用资源 (arrays.xml, colors.xml, strings.xml)
- Overdraw warnings (layout 背景重复)
- TooManyViews (activity_settings.xml: 431 views)
- KTX扩展建议 (SharedPreferences.edit, String.toColorInt等)

### 2. **依赖更新** - 优先级：P3
- Gradle 8.13 → 8.14.6
- compileSdk 35 → 36  
- compose-bom 2024.12.01 → 2026.09.00
- material-icons-extended 1.7.5 → 1.7.8
- appcompat 1.6.1 → 1.8.0
- activity-compose 1.9.3 → 1.13.0

### 3. **代码规范** - 优先级：P3
- 硬编码路径 (GroupStore.kt /data/..., 合理：LSPosed特殊环境)
- Modifier parameter 位置 (Compose最佳实践)
- Redundant labels in manifest

## 四、安全性

### 1. **已正确实现**
- 跨进程镜像权限：666 + world-readable
- Provider封装正确
- su提权有超时保护
- 异常全部捕获，不会崩微信

### 2. **潜在风险** - 优先级：P3
- /data/local/tmp 路径硬编码（无替代方案，注释完整）
- 内部 inset resource (navigation_bar_height，已有warning)

## 五、修复计划

### 阶段一：关键修复（P0，立即）
1. ✅ 添加 KILL_BACKGROUND_PROCESSES 权限
2. ✅ API 26/27 兼容：所有 API 调用加版本检查
3. ✅ DexKit 全局单例化

### 阶段二：性能优化（P1，本次）
1. ✅ 验证热路径无阻塞
2. ✅ 验证synchronized范围最小化
3. ✅ 清理未使用资源

### 阶段三：质量提升（P2-P3，后续）
1. 依赖更新（测试后逐步升级）
2. Compose Modifier 规范化
3. Layout 优化（拆分 activity_settings.xml）
4. KTX 迁移（代码风格统一）
