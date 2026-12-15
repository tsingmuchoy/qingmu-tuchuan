# 清木图传开发日志

每次应用更新在这里新增一节。请写明动机、关键代码入口、可重复的验证和已知限制；GitHub Release 另附 APK。只更新文档不产生新的 APK 版本。

## 0.7.3 · 让液态玻璃能看见真实折射

- **问题**：旧主题的面板只对平滑的绘制背景取样，色散和位移缺乏可见细节。
- **实现**：`LiveGlassDrawable.java` 使用带边缘余量的面板级 RenderNode 重绘后面的真实视图，再通过 AGSL 对 RGB 分别取样。首页状态条采样独立光带层；照片下载浮栏采样照片墙；监看上下控件采样下层预览。只在界面叠层工作，不修改相机帧或导出原片；监看玻璃重绘有频率上限，不调用全屏截图。
- **验证**：`tools/tests/live_glass_shader.py` 验证实际底图的位移、RGB 分色和运动；`tools/tests/android/theme-smoke.sh` 覆盖主题即时切换、旧机渐变降级，以及 API 33 的真实视图硬件合成。物理设备仍应实测。
- **兼容**：折射和色散使用 Android 13+ RuntimeShader；Android 8 至 12 仍能切主题并看清透渐变，不宣称具备相同光学效果。

## 0.7.2 · 主题即时切换

- **问题**：v0.7.1 把新主题套到已经存在的页面和资源上。偏好已保存，但部分设备要退出再打开才看到完整主题。
- **改动**：`app/src/main/java/com/qingmu/tuchuan/MainActivity.java` 的 `applyThemeChoice` 使用 Android 官方的 Activity 重建流程；`ThemeHandoff` 在进程内保留页签、筛选、照片列表位置、下载状态、未保存的相机输入。界面重新绑定现有相机控制器与掉线通知，不结束应用进程。
- **验证入口**：`tools/tests/android/theme-smoke.sh` 实际点按主题菜单，按顺序切换松林绿、液态玻璃、夜幕蓝和经典黑黄；验证页面和选中颜色、未提交输入及相同进程。API 27 验证渐变降级，API 33 验证着色器加载。该用例不是相机真机互通测试。

## 0.7.1 · 六色光孔、配色和导入

- **界面**：四套主题；`Ui.java` 与 `res/values/themes.xml` 存放配色。黑底六色光孔由 `tools/gen_launcher_icon.py` 生成，改图标要修改生成器。
- **玻璃**：`GlassVisuals.java` 的 AGSL 在 Android 13+ 对应用背景做边缘折射与 RGB 分色；不取景、不修改相片。旧系统用渐变。开发期检查：`tools/tests/glass_shader.py`。
- **相机**：`CameraFlow.java` 约束连接和列表回调的生命周期，`CameraCapabilities.java` 分离标准 PTP 和尼康命令，`DownloadService.java` 处理原片、重试与队列。详情见 [操作流程](docs/operation-flow.md)；其他机型真机能力不能由模拟测试推断。
- **发布**：[GitHub v0.7.1](https://github.com/tsingmuchoy/qingmu-tuchuan/releases/tag/v0.7.1)。

## 0.7.0 · 重做图传与监看

- [GitHub v0.7.0](https://github.com/tsingmuchoy/qingmu-tuchuan/releases/tag/v0.7.0)：分离事件与命令通道，重新设计导入断点及监看、ISO 写入回读；`tools/tests/rebuild.sh` 用模拟相机验证。

## 构建

见 `build-manual/build-release.sh <versionCode> <versionName>`。正式 APK 必须与前版保持包名和签名；不要把签名材料写入仓库。发版时核对 GitHub Latest 和公开下载的校验值。
