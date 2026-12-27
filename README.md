# List · Windows 软件（网页套壳版）

网页版 List 什么都不变，搬到 Windows 桌面：界面是本地 HTML/CSS/JS，
由 pywebview 加载，和网页版一样的配色排版（米白 / 深灰黑 / 金 / 深红，
卡片圆角阴影）。不再是之前那个手绘界面。

## 功能

- 吸顶双时钟：北京时间（金色大字）+ 东京时间对照，实时显示秒数；右侧显示今日轮次进度
- 四标签工作台：今日、10天规划、统计、提醒；日期与 Kit 陪学卡集中在今日页，签名可切换并保存
- 今日学习安排：查看前后日程、历史补打卡、轮次备注与完成标准；未来日期可查看但不可提前打卡
- 10天规划：10天两行五列总览、周历、月历共用一份日程；支持全天或定时安排、添加/删除/完成，轮次打卡与日历完成状态同步
- 规划表单可为定时安排启用到点提醒；提醒页集中管理，提醒支持加入计划、稍后 10 分钟或忽略
- 私人计划从本机配置加载；可在系统设置导入 JSON 模板。仓库仅含通用示例模板，首次运行会复制到本机并生成日期
- 专注时钟：25/50/90 分钟预设 + 自定义分钟，顺时针正计时 / 逆时针倒计时可切换
- 艾宾浩斯复习独立展示：完成学习轮次或计划后，系统按 1/3/7/15/30 天记忆曲线生成对应日期的复习内容，并填入复习轮
- 统计：连续达标天数、各科完成率、累计轮次、10 天进度柱状图；4 轮达标 / 5 轮优秀 / 6 轮拉满
- **单窗工作台**：今日轮次、专注计时、复习、日程和统计集中在一个清晰界面，
  无悬浮挂件干扰，操作和滚动更流畅。
- **开机自启动**：主窗开关控制，写注册表 HKCU Run（免管理员），可随时关
- **检查更新**：启动时检查 GitHub Releases；确认更新后自动下载、校验 SHA-256、替换并重启
- **隐私**：计划配置 `plans.json`、打卡和日程 `state.json` 均保存在本机
  `%LOCALAPPDATA%\List\data\`，不会随源码或发布包上传
- 数据保存在本机 `%LOCALAPPDATA%\List\data\state.json`，源码版和 EXE 版共用，
  原子保存并保留备份，旧位置可自动迁移

## 运行（Windows）

前提：已安装 Python 3.10+（python.org，安装时勾选 Add python.exe to PATH），
Windows 10/11 自带 Edge WebView2 运行时（没有的话 pywebview 会提示安装）。

1. 解压压缩包到任意英文路径，如 `E:\List-Windows`
2. 进入 `windows` 文件夹，双击 `run.bat`
   （第一次运行会自动安装 pywebview，也可以先双击 `install-deps.bat` 手动装依赖）
3. 主窗包含全部功能；开机自启开关在主窗底部「系统与自启」

手动运行等效命令：

```bat
cd windows
pip install pywebview
python list_app.py
```

## 打包成 exe（可选）

双击 `windows\build.bat`，自动装 PyInstaller 并打包，
产物 `windows\dist\List.exe`（单文件、无黑窗口，网页界面、示例模板与 Kit 图已打入；本机私人配置不会打入）。
打包脚本还会自动创建：
- 桌面快捷方式 `List.lnk`
- 开始菜单快捷方式 `List.lnk`

之后双击 exe 即可，不需要 Python。数据存在 `%LOCALAPPDATA%\List\data\state.json`，
源码版和打包版共用此目录，切换启动方式也不会分叉。
注意：exe 必须在 Windows 电脑上打包，压缩包里没有现成 exe。
GitHub Release 按平台分别使用 `windows-v*` 和 `android-v*` 标签。
Windows 更新器只检查 Windows Release；Android 更新器只检查 Android Release。
推送 Windows 标签时，GitHub Actions 构建并附加 EXE；Android APK 由本机脚本签名构建后单独发布。

## Android 版

Android 版使用 WebView 直接加载 `windows/web/index.html`，不另做原生界面，也没有悬浮挂件。
Windows 与 Android 共用同一份 HTML；APK 从这份源码目录直接打包页面和 `plans.example.json`。
计划 JSON 可在应用内选择并导入，只写入 Android 应用私有的 `files/data/`，不会写回源码、
APK 或 Windows 上的个人文件；打卡和日程也只保存在手机本地，Android 云备份已关闭。
Release 更新检查仍在共用界面中；获取新 APK 后由 Android 系统确认安装。
本机打包脚本当前生成 v1.0.2（versionCode 3）；构建不会自动发布或覆盖 GitHub Release。

在 Windows 上运行 `android\build-release.ps1` 会执行 Android 单元测试、构建并验证签名，
并审计 APK 内 HTML 与 Windows 源文件一致、只含通用示例计划；产物为 `android\List.apk`。
本机现有签名密钥位于 `%LOCALAPPDATA%\List\signing\`，由当前 Windows 用户的 DPAPI 保护；
后续 APK 更新必须沿用此密钥，不能提交密钥或其密码。此脚本只在签名材料缺失时首次生成密钥。

## 测试

```bat
cd windows
python -m unittest discover -s tests -v
```

Android 单元测试与 Release 构建由 `android\build-release.ps1` 一起执行。

覆盖：本机配置加载、轮次换算、双时区换算、专注正倒计时、艾宾浩斯到期、
数据往返（含每轮备注）、损坏降级、日程到期、自启命令、JS 桥接层和退出逻辑。

退出方式：点击主窗「退出 List」，或关闭窗口直接退出程序。

## 目录结构

```
List-Windows/
├─ README.md
├─ windows/
│  ├─ list_app.py        主程序（pywebview 单窗 + JS 桥接）
│  ├─ core.py            计划/计时/复习/数据纯逻辑
│  ├─ updater.py         GitHub Release 检查、下载校验与 Windows 更新
│  ├─ version.txt        源码运行版本；发布版由标签写入
│  ├─ autostart.py       开机自启（注册表开关）
│  ├─ web/index.html     主界面（复刻网页版 List）
│  ├─ web/plans.example.json  通用示例计划（不是私人计划）
│  ├─ assets/kit.png     Kit 高清透明图（用户原图抠底，形象未改）
│  ├─ assets/kit.ico     程序图标
│  ├─ requirements.txt   pywebview
│  ├─ run.bat / install-deps.bat / build.bat
│  └─ tests/             单元测试
└─ android/              Android WebView 应用源码与本机签名打包脚本
```

## 说明

- 计划与打卡属于个人数据：不要把 `plans.json`、`state.json` 或备份文件提交到公开仓库。
- 公开仓库 Release 由 `.github/workflows/windows-release.yml` 在推送 `windows-v*` 标签后构建；
  Windows 更新器只读取 `windows-v*` Release 的 `List.exe`，并要求 GitHub 提供有效 SHA-256 摘要。
