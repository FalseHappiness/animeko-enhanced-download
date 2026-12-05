# 增强版固定签名

`animeko-enhanced.jks` 是 **Animeko 增强版** 的固定签名密钥（PKCS12，别名 `animeko-enhanced`，密码同为 `animeko-enhanced`，RSA 4096，有效期至 2054 年）。

三点作用：

1. **与原版不同签名**：原版 Animeko 用官方密钥签名，本密钥与之无关，因此增强版可以和原版同时安装、互不覆盖。
2. **增强版之间同签名**：所有增强版 APK 都由这把密钥签署，`versionCode` 相同或更高时可直接覆盖安装升级旧版本，不需要先卸载（不会丢数据）。
3. **可复现构建**：密钥随仓库提供，GitHub Actions 与本地构建签出的包证书一致，任何人都能验证 `apksigner verify --print-certs` 的 SHA-256 是否一致。

```
certificate SHA-256: 29:D1:9F:00:63:EE:01:0C:71:F7:A4:A6:09:69:39:68:2E:CD:A1:73:95:0C:D2:7C:67:AA:7B:C6:EA:A3:7A:BC
```

> 这是公开的社区构建密钥，**不适合**上架应用商店，也不要用它签名任何需要保密的产物。若要用于正式分发，请自行替换本文件并同步修改 `.github/workflows/enhanced-release-apk.yml` 与 `app/android/build.gradle.kts` 中的口令。
