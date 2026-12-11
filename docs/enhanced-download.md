# 下载库增强版 (animeko-enhanced-download)

这是 [Animeko](https://github.com/open-ani/animeko) 的一个增强版分支, 只改下载相关功能: 让每个下载好的剧集落到用户指定的文件夹,
按番剧与来源分好目录, 文件按集数命名, 并且可以额外生成 Kodi / Jellyfin / Emby 能直接识别的本地元数据.

应用标识与原版不同, **可以与官方版本同时安装、同时运行, 两者数据互不影响**.

## 新增功能

1. **自定义下载库目录**: 设置 → 存储 → 下载库, 可以选任意文件夹 (桌面端有文件夹选择器), 也能直接打开该目录.
2. **下载完成自动整理**: 每个剧集下载完成后, 自动把视频放进下载库, 不需要手动导出.
3. **清晰的目录结构** (默认, 按来源分组):
   ```
   下载库/
     孤独摇滚！/
       ANi/
         01 第一话.mkv
         02 第二话.mkv
   ```
   同一番剧、同一来源 (字幕组或数据源) 的视频总是落在同一个文件夹; 集数补零, 按文件名排序就是按集数排序, 整个文件夹直接复制即可带走.
4. **媒体中心模式**: 设置里切换目录结构为 `番剧 / Season / SxxExx`, 文件名形如 `孤独摇滚！ S01E01 第一话.mkv`,
   Kodi、Jellyfin、Emby 都能识别为同一部番剧的不同集.
5. **可选媒体元数据**: 打开"生成媒体中心元数据"后, 每个视频旁会写入同名 `.nfo` (含番剧 ID、集数、标题),
   番剧文件夹根目录写入 `tvshow.nfo`. `uniqueid type="bangumi"` 保留了 Bangumi 条目 ID, 便于媒体中心继续在线刮削封面与简介.
6. **只存一份**: 网页 (m3u8 / HTTP) 来源的剧集下载完成后会被**直接移动**到下载库 (同一磁盘是瞬时 rename),
   `Android/data/me.him188.ani.enhanced/files/Movies/web-m3u/` 这类缓存目录里不会留下第二份;
   播放时也直接读下载库里的那份文件, 不再改动缓存. BT 来源仍用硬链接, 因为文件还要继续做种,
   跨磁盘或 FAT32 等不支持硬链接的文件系统会自动退回复制.
7. **幂等与安全**: 重复整理不会覆盖已有文件; 同一集存在另一份内容 (例如另一分辨率) 时自动改用 `01 第一话 (2).mkv`, 不破坏已整理好的文件.
8. **下载后校验**: 每个视频整理完成后会做容器级完整性检查 (大小、文件头与扩展名是否匹配、MP4 的 `moov`、MKV 的 EBML Segment 等),
   再用 ffmpeg 把整集解码一遍 (`-f null`, 不改动文件), 这样"前面能播、后面花屏或卡死"的文件也能查出来.
   只有校验通过的文件才会进入下载库, 校验失败的保留原始文件并登记为问题项.
   通不过校验的视频会在"下载库"设置页列出, 带圆圈感叹号标记, 可以单条查看原因, 也可以勾选多条 (支持全选) 批量"重试所选"或"删除所选".
   重试会重新走下载流程, 落点仍然是同一个下载库位置.
9. **不影响缓存**: 下载库和缓存目录是两个目录. 清理缓存不会删除下载库里的文件, 下载库被误删也不会影响缓存与做种.

## 设置项

| 设置 | 说明 |
| --- | --- |
| 自动整理到下载库 | 下载完成后自动整理, 默认开启 |
| 下载库目录 | 目标文件夹; 桌面端默认 `~/Downloads/Animeko`, Android 默认应用外部目录下的 `download-library` |
| 目录结构 | `番剧/来源/集数` 或媒体中心的 `番剧/Season/SxxExx` |
| 文件命名 | `01.mkv` 或 `01 第一话.mkv` |
| 生成媒体中心元数据 | 写入 `.nfo` 与 `tvshow.nfo` |
| 优先使用硬链接 | 同一磁盘零额外占用, 否则复制 |
| 完整解码校验 | 用 ffmpeg 整集解码一遍, 能发现中后段损坏; 关闭后只查容器结构 |
| 校验后删除缓存副本 | 通过校验后不留第二份文件, 播放直读下载库 |
| 剧集页显示相关推荐 | 关闭后剧集页底部不再出现相关推荐 (该位置含官方推广位), 默认关闭 |
| 立即整理全部已完成下载 | 对已经下载完的剧集补做一次整理 |

Android 上受系统存储权限限制, 下载库只能是应用有权访问的目录 (默认在应用外部目录下), 其余逻辑与桌面端一致.

## 与原版共存

| | 官方版 | 增强版 |
| --- | --- | --- |
| Android 包名 | `me.him188.ani` | `me.him188.ani.enhanced` |
| 桌面数据目录 | `%APPDATA%\Him188\Ani` | `%APPDATA%\Him188\Ani-Enhanced` |
| 桌面包名 | `Ani` | `Ani-Enhanced` |
| 应用名 | Animeko | Animeko 增强版 |

包名与数据目录都不同, 因此可以同时安装、同时登录同一个账号, 缓存、下载、播放进度互不干扰.

## 自动更新

增强版的"检查更新"不再走官方更新服务器 (那里只会下发官方安装包), 而是读取本仓库
`FalseHappiness/animeko-enhanced-download` 的 GitHub Releases: tag 形如 `v4.9.0-dev-enhanced.14`,
比较时先比上游版本号, 相同再比 `-enhanced.<N>` 序号. 序号在 CI 打包时从 tag 注入, 所以装好的包能正确判断自己是不是最新.
桌面端的发布物是压缩包, 无法像安装器那样自动安装, 检查到新版本时会直接打开对应的 Release 页面.

## 与上游同步

改动遵循"新功能独立成包, 老文件只加钩子"的原则, 便于跟随上游更新:

- 新增代码集中在 `app/shared/app-data/src/commonMain/kotlin/domain/media/library/` (目录与命名规则、整理服务、平台文件操作).
- 对上游文件的改动只有几处, 都是小钩子:
  - `MediaCacheSettings` 增加下载库设置字段;
  - `CommonKoinModule` 注册 `DownloadLibraryManager` 并在媒体缓存启用时启动它;
  - 桌面与 Android 的 Koin 模块各注册一个默认目录;
  - 设置页新增一个分组, 以及在三个平台的 `CacheDirectoryGroup` 里各加一行调用.

同步上游时:

```bash
git remote add upstream https://github.com/open-ani/animeko.git
git fetch upstream
git rebase upstream/main   # 冲突基本只会出现在上面列出的几个钩子文件
```

## 构建

仓库沿用上游的 CI: 推送到 `main` 会触发 `.github/workflows/build.yml`, 产出

- `ani-windows-x64.zip` (Windows x64 免安装版, 解压运行 `Ani-Enhanced.exe`);
- `ani-android-arm64-v8a-debug.apk` (Android arm64-v8a 安装包).

如需自行构建:

```bash
./gradlew createReleaseDistributable :ci-helper:prepareDevBuildDesktopPackage   # Windows 上执行
./gradlew assembleDefaultDebug                                                  # Android
```
