# 星布谷地自定义照片

给《星布谷地》(`com.miHoYo.Planet`) 的相册照片换上自定义图片：
**拍照 → 保存 → 点星标收藏**

---

## 1. 原理

游戏拍照时用 Vulkan 把画面回读到 CPU（三个尺寸）：

| 回读尺寸 | 文件 | 用途 |
|---|---|---|
| 1639×703 | `.cache` | 本地全屏图 |
| **1636×700** | **`.up`** | **上传到云端的图** |
| 256×108 | `.tn` | 图片缩略图 |

App 把你选的图预渲染成这三个尺寸（RGBA、上下翻转补偿），Frida 脚本在
`vkCmdCopyImageToBuffer` 回读完成（fence/idle）后、编码上传之前替换像素。

---

## 2. 构建

```bash
# 环境：JDK 21（Android Studio JBR 即可）、Android SDK（compileSdk 36）
```

依赖：AGP 8.9.3 / Kotlin 2.1.20 / Compose BOM 2025.05.01 / material3 1.4.0-alpha14（Expressive）。

---

## 3. 使用

### 3.1 准备

1. 设备已 root
2. **给 App 授权 root**：首次打开 App 时在 Magisk/Kitsune 弹窗里允许；

### 3.2 使用

1. 打开 App → **选择图片**；
2. 选择 **模糊边** 或 **裁满画幅**；
3. 点 **应用并启动**：App 会
   - 生成三张载荷 → 复制到 `/data/local/tmp/svpatch/`
   - 写入 gadget 配置与 hook 脚本
   - `setprop wrap.com.miHoYo.Planet LD_PRELOAD=.../libfrida-gadget.so`
   - 启动游戏，20 秒后自动清除该属性（避免以后每次启动都注入）
4. 游戏内：进世界 → 相机 → 拍照 → 保存；
5. 相册里点这张照片右下角 **星标收藏**。

### 3.3 关闭 / 排查

- **关闭注入**：清除 wrap 属性并删除 `/data/local/tmp/svpatch`。
- **查看注入日志**：读取游戏侧日志
  `/sdcard/Android/data/com.miHoYo.Planet/files/svpatch-log.txt`，
  其中会显示 `[patch] 1636x700` 等记录，表示像素替换已生效。
- **诊断**：显示 su 探测路径、root、包可见性等原始命令输出。

---

## 4. 代码结构

```
app/src/main/java/com/starvalley/albumstudio/
├── MainActivity.kt        Compose 入口
├── PatchManager.kt        root/su 探测、文件下发、wrap 属性、启动游戏
├── ImagePipeline.kt       解码/裁切/模糊边/裁满、RGBA 翻转、三尺寸载荷
└── ui/
    ├── HomeScreen.kt      MD3E 主界面（预览、模式切换、状态、日志）
    └── theme/Theme.kt     MaterialExpressiveTheme + 形状/配色
app/src/main/assets/
├── libfrida-gadget.so     Frida Gadget（android-arm64, 17.31.0）
└── starvalley_vk_patch.js 采集层注入脚本（全量 try/catch，日志写文件）
```

---

## 5. 注意事项

- 云端存的是 1636×700 图片大小，不是原分辨率。
- 游戏更新可能改变 Vulkan 回读尺寸或 `vkAcquireNextImageKHR` 的导出偏移，
  届时需要重新确认（症状：日志里没有 `[patch]`）。
- 首次启动游戏会注入一次，之后属性被清空，正常启动不再加载 gadget。
