> [!NOTE]
> ## Fork 说明 / Fork Notice
>
> 本仓库基于上游 [`pppscn/SmsForwarder`](https://github.com/pppscn/SmsForwarder) 精简定制，专注于稳定的核心转发能力与 Root 后台保活：
>
> - **保留的核心功能（Retained Core）**：
>   - **通话（来电/去电/未接）**、**短信**、**应用通知** 监听与转发
>   - 全部 **16 种发送通道**、规则引擎、转发日志与按需获取的电量/本机 IP 模板标签
>   - **离线本地 JSON 备份与恢复**（保留本机 SIM/设备标识，导入时默认重置 Root 保活为关闭）
>   - 可选的 **Cactus** 非 Root 保活回退与距离传感器息屏
> - **精简移除的非核心模块（Pruned Non-Core）**：
>   - 移除内网穿透 **Frpc**（含 `frpclib.aar`）、**HttpServer（AndServer）**、**HttpClient 远程控制**、**自动任务（Auto-Tasks）**、**GPS 定位**、**蓝牙扫描**、**短信远程指令**
>   - 移除冗余的 **SlidingRootNav 侧滑抽屉**、**SplashActivity 启动屏**、**AgentWeb / MarkdownView 内置浏览器** 及上游 **友盟统计（UMeng）** / **XUpdate** / Gitee 帮助 / 赞助 / 协议页面与静态资源（`MainActivity` 直接冷启动，零外部链接与 `ACTION_VIEW` 劫持）
>   - 移除 **22 项非必要权限** 及传递合并的敏感权限/相机硬件特性声明（`tools:node="remove"`），数据库迁移至 Room v22（`MIGRATION_21_22` 删除 `Frpc`/`Task` 表）
> - **全新 Material 3 DayNight 界面与内置精简转发模板**：
>   - **Material 3 深浅色设计系统（`material:1.9.0`）**：基于 `Theme.Material3.DayNight.NoActionBar` 与 Precision Slate-Blue 语义色阶，支持跟随系统 / 浅色 / 深色模式切换；单层 **4 标签 M3 底部导航（日志 / 规则 / 通道 / 设置）**，将应用列表、离线 JSON 备份与精简版本信息收口至「设置 → 工具与数据」
>   - **现代化信息层级**：日志页新增 **「全部」统一时间流**、类型筛选 Chip 与顶部实时 **保活状态条**（点击直达保活卡片）；设置页采用 M3 分组卡片与顶部 **Root 保活 Hero 状态卡**；规则与通道页采用简洁卡片、直连开关与 M3 BottomSheet / FAB
>   - **内置 Bark 与多渠道精简模板预设（`TemplatePresets`）**：内置 **极简清爽（Bark 推荐）**、**验证码优先（锁屏直出）**、**结构卡片（多渠道通用）**、**详细运维（多卡多机）** 与 **自定义** 5 套预设（完全兼容旧自定义模板），新增 `{{SENDER_DISPLAY}}`、`{{VERIFY_CODE}}`、`{{VERIFY_CODE_PREFIX}}`、`{{SHORT_TIME}}`、`{{SOURCE_META}}`、`{{TYPE_LABEL}}` 6 个智能标签、全局标题模板、Bark 快捷标题芯片与基于真实引擎的实时锁屏预览，同时修复 `MsgInfo` 复合正则标签替换缺陷
> - **系统与 16 KB 页面兼容（Android 5.1 – Android 16）**：
>   - `minSdk` 调整为 **22（Android 5.1+）**，`targetSdk = 33`，并排除仅用于 API < 22 的 4 KB 对齐 `conscrypt-android` JNI 库
>   - 打包产物为 **100% 纯 Java/Kotlin 单一通用 APK（零 `.so` 原生库）**，原生兼容 Android 15/16 16 KB 页面大小设备（并保留上游 Android 16/17 长短信分段修复）
> - **新增：Root 后台保活与无延迟转发（适配 Android 8–16 / Magisk / KernelSU / APatch / SuperSU，已在 Realme UI 7.0 / ColorOS 16.1 CN / Android 16 拔电熄屏与深度 Doze 真机验证）**：
>   - **省电、AppOps 与厂商 HANS Keep-Alive 白名单**：自动豁免 Doze 电池优化、设置 AppOps（`RUN_IN_BACKGROUND` / `RUN_ANY_IN_BACKGROUND` / `WAKE_LOCK` / `START_FOREGROUND`，Android 13–16 附加 `ACCESS_RESTRICTED_SETTINGS`，Android 15–16 附加 `RECEIVE_SENSITIVE_NOTIFICATIONS`）、调整 Standby Bucket 并豁免应用休眠；在 ColorOS / Realme UI / OxygenOS 上通过 `RootOemBridge` 注册官方 `hans_airview_keep_alive`、清除 `/data/system/doze_wl_invalid.xml` 失效白名单陷阱并同步 `allow_prohibit_app.xml` / `background_protect_list` / `StartupProvider`，防止拔电熄屏及深度 Doze 下被 HANS / OFreezer 冻结或断网（关闭总开关时通过 `disableAndClean` 自动撤销）
>   - **进程防杀与 cgroup v2 祖先解冻**：设置 `oom_score_adj`（默认 `-900`）保护主进程与 `:bg` 进程，检测 `cgroup.events` 并沿 cgroup v2 祖先链（如 `/sys/fs/cgroup/apps/uid_<uid>/cgroup.freeze`）自上而下解冻与 `SIGCONT` 恢复
>   - **直连 WakeLock 转发管线（`SendDispatcher`）**：即时短信、通话与应用通知转发直接在主进程 `Dispatchers.IO` 上持 `PARTIAL_WAKE_LOCK` 与 `goAsync()` 防 ANR 保护执行，绕开容易在深度 Doze / HANS `proxyJobs` 下被延迟的 WorkManager `:bg` 队列（保留 WorkManager 作为延迟重试与异常兜底）
>   - **独立 Root 看门狗守护进程**：通过 `su` 启动脱离应用进程的 POSIX shell 守护循环（原子锁 + PID 文件 + 停止标志，防重复实例），定时巡检并刷新 `oom_score_adj`、解冻状态与 HANS Keep-Alive，即使遭遇 `am force-stop` 也能携带 `-f 0x00000020`（`FLAG_INCLUDE_STOPPED_PACKAGES`）以 `-a START` 自动拉起 `ForegroundService`；巡检 `NotificationService` 时先校验 `enabled_notification_listeners` 与绑定状态（`hasBound=true`），仅在缺失或解绑时重新授权，避免周期性断开重连抖动；支持 Direct Boot 设备加密存储
>   - **设置页控制与实时诊断**：在 `通用设置 -> 保活设置` 提供总开关、分项子开关（含 ColorOS / Realme UI / OxygenOS 可选关闭「睡眠待机优化」`deepsleep_switch_state` 子开关，关闭后自动还原原值）、巡检间隔（10–300 秒）、实时状态诊断（Root 授权 / 看门狗 PID / `oom_score_adj` / Doze 与失效白名单陷阱检测 / 冻结状态 / ColorOS 后台白名单与 HANS Keep-Alive 状态 / 睡眠待机断网风险告警 / 最近任务隐藏提示）以及「立即应用 / 刷新状态」操作

---

![SmsForwarder](pic/SmsForwarder.png)

# SmsForwarder-短信转发器

[English Version](README_en.md)

[![GitHub release](https://img.shields.io/github/release/pppscn/SmsForwarder.svg)](https://github.com/pppscn/SmsForwarder/releases) [![GitHub stars](https://img.shields.io/github/stars/pppscn/SmsForwarder)](https://github.com/pppscn/SmsForwarder/stargazers) [![GitHub forks](https://img.shields.io/github/forks/pppscn/SmsForwarder)](https://github.com/pppscn/SmsForwarder/network/members) [![GitHub issues](https://img.shields.io/github/issues/pppscn/SmsForwarder)](https://github.com/pppscn/SmsForwarder/issues) [![GitHub license](https://img.shields.io/github/license/pppscn/SmsForwarder)](https://github.com/pppscn/SmsForwarder/blob/main/LICENSE)

--------

短信转发器——不仅只转发短信，备用机必备神器！

监控Android手机短信、来电、APP通知，并根据指定规则转发到其他手机：钉钉群自定义机器人、钉钉企业内机器人、企业微信群机器人、企业微信应用消息、飞书群机器人、飞书企业应用、邮箱、bark、webhook、Tele****机器人、Server酱、PushPlus、手机短信等。

包括主动控制服务端与客户端，让你轻松远程发短信、查短信、查通话、查话簿、查电量等。（V3.0 新增）

自动任务・快捷指令，轻松自动化，助您事半功倍，更多时间享受亲情陪伴！（v3.3 新增）

> 注意：从`2022-06-06`开始，原`Java版`的代码归档到`v2.x`分支，不再更新！

> `v3.x` 适配 Android 4.4 ~ 13.0

> `加入SmsF预览体验计划`（在线更新每周构建版，率先体验新版&修复BUG）

**升级操作提示：**

- `加入SmsF预览体验计划`后在线更新（`关于软件`页面开启，`v3.3.0_240305+`适用）
- 手动下载：https://github.com/pppscn/SmsForwarder/actions/workflows/Weekly_Build.yml

--------

## 特别声明:

* 本仓库发布的`SmsForwarder`项目中涉及的任何代码/APK，仅用于测试和学习研究，禁止用于商业用途，不能保证其合法性，准确性，完整性和有效性，请根据情况自行判断。

* 任何用户直接或间接使用或传播`SmsForwarder`的任何代码或APK，无论该等使用是否符合其所在国家或地区，或该等使用或传播发生的国家或地区的法律，`pppscn`和/或代码仓库的任何其他贡献者均不对该等行为产生的任何后果（包括但不限于隐私泄露）负责。

* 如果任何单位或个人认为该项目的代码/APK可能涉嫌侵犯其权利，则应及时通知并提供身份证明，所有权证明，我们将在收到认证文件后删除相关代码/APK。

* 隐私声明： **SmsForwarder 不会收集任何您的隐私数据！！！** APP启动时发送版本信息发送到友盟统计；手动检查新版本时发送版本号用于检查新版本；除此之外，没有任何数据！！！

* 防诈提醒： `SmsForwarder`完全免费开源，请您在 [打赏](https://gitee.com/pp/SmsForwarder/wikis/pages?sort_id=4912193&doc_id=1821427) 前务必确认是否出于自愿？本项目不参与任何刷单返利担保！**请您远离刷单返利陷阱，谨防网络诈骗！**

--------

## 工作流程：

![工作流程](pic/working_principle.png "working_principle.png")

--------

## 界面预览：

![界面预览](pic/screenshots.jpg "screenshots.jpg")

更多截图参见 https://github.com/pppscn/SmsForwarder/wiki

--------

## 下载地址

> ⚠ 首发地址：https://github.com/pppscn/SmsForwarder/releases

> ⚠ 国内镜像：https://gitee.com/pp/SmsForwarder/releases

> ⚠ 网盘下载：https://wws.lanzoui.com/b025yl86h 访问密码：`pppscn`

--------

## 使用文档【新用户必看！】

> ⚠ GitHub Wiki：https://github.com/pppscn/SmsForwarder/wiki

> ⚠ Gitee Wiki：https://gitee.com/pp/SmsForwarder/wikis/pages

![使用流程与问题排查流程](pic/Troubleshooting_Process.png "Troubleshooting_Process.png")

--------

## 反馈与建议：

+ 提交issues 或 pr
+ 加入交流群（群内都是机油互帮互助，禁止发任何与SmsForwarder使用无关的内容）

|                      TG Group                       |
|:---------------------------------------------------:|
|         ![TG Group](pic/tg.png "TG Group")          |
| [+QBZgnL_fxYM0NjE9](https://t.me/+QBZgnL_fxYM0NjE9) |

## 感谢

> [感谢所有赞助本项目的热心网友 --> 打赏名单](https://gitee.com/pp/SmsForwarder/wikis/pages?sort_id=4912193&doc_id=1821427)

> 本项目得到以下项目的支持与帮助，在此表示衷心的感谢！

+ https://github.com/xiaoyuanhost/TranspondSms (项目原型)
+ https://github.com/xuexiangjys/XUI （UI框架）
+ https://github.com/xuexiangjys/XUpdate （在线升级）
+ https://github.com/getActivity/XXPermissions (权限请求框架)
+ https://github.com/mainfunx/frpc_android (内网穿透)
+ https://github.com/gyf-dev/Cactus (保活措施)
+ https://github.com/yanzhenjie/AndServer (HttpServer)
+ https://github.com/jenly1314/Location (Location)
+ https://gitee.com/xuankaicat/kmnkt (socket通信)
+ [<img src="https://resources.jetbrains.com/storage/products/company/brand/logos/jetbrains.svg" alt="GitHub license" style="width：159px; height: 32px" width="159" height="32" />](https://jb.gg/OpenSourceSupport)  (License Certificate for JetBrains All Products Pack)

--------

## 如果您觉得本工具对您有帮助，不妨在右上角点亮一颗小星星，以示鼓励！

<p align="center">
  <a href="https://github.com/pppscn/SmsForwarder/tree/star-history">
    <img alt="Star History Chart" src="https://raw.githubusercontent.com/pppscn/SmsForwarder/refs/heads/star-history/star-history.svg" />
  </a>
</p>

--------

## LICENSE

BSD
