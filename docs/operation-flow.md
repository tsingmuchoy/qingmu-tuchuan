# 清木图传：操作流程与机型能力

- 连接或读取照片期间防重复提交，切换连接后忽略迟到回调。相机卡列表刷新失败保留上一份可用列表。
- 选片页直接刷新；未完成任务可以原地重试。去重按当前相机的文件句柄，而非文件名。JPEG 与 RAW 只有在文件名、文件夹和拍摄时间匹配时才合成一组。记录、电量、下载按钮的状态均与当前连接一致。
- 监看绑定前台和页面状态。导入原片时暂缓拉预览画面；结束后恢复。后台留住必要录制或传输状态，不在后台持续拉监看帧。
- 已知尼康采用原有配置并读取真机能力。通用 PTP 连接使用机身声明的标准操作，不能据此保证其他厂牌的连接方式、监看或厂商扩展；页面区分可尝试、未开放。模拟机型不等于真机适配认证。
- 四个主题独立于监看滤镜和相片导出。液态玻璃在 API 33+ 用 AGSL 对应用拥有的真实下层视图逐通道采样，包括浮栏下面的照片网格和监看控件下的预览；对齐滚动位置，不改变相机帧或成片。Android 8 至 12 使用清透渐变替代，不运行着色器。

## 参考

- [libgphoto2 PTP 实现](https://github.com/gphoto/libgphoto2/tree/master/camlibs/ptp2)：参考标准操作与厂商扩展的分层；本轮没有引入库或复制实现。
- [AndroidX CameraX 源码](https://github.com/androidx/androidx/blob/androidx-main/camera/camera-lifecycle/src/main/java/androidx/camera/lifecycle/LifecycleCamera.java)：参考预览随生命周期管理；不把手机相机接口拿来假装控制外部机身。
- [Android RuntimeShader](https://developer.android.com/reference/android/graphics/RuntimeShader)：应用内背景采样和低版本降级。

## 验证方法

`tools/tests/rebuild.sh` 使用模拟相机覆盖基础协议流程，`tools/tests/glass_shader.py` 用桌面 Skia 编译同一着色器并验证三通道、边缘、位移和移动采样。后者是开发期测试，不是 APK 依赖，不代替 Android 设备上的运行回归。
