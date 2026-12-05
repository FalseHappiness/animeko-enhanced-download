# 增强版固定签名

增强版 APK 的签名私钥 **不进仓库**，只以 base64 形式保存在仓库 Secret：

```
ENHANCED_SIGNING_KEYSTORE_BASE64
```

工作流 `Enhanced Release APK` 在构建前把它解码到 `signing/animeko-enhanced.jks`（该路径已加入 `.gitignore`），随即用 `keytool` 打印指纹自检，构建后再用 `apksigner verify --print-certs` 验证产物确实由这把密钥签署。

密钥参数：PKCS12，别名 `animeko-enhanced`，store/key 口令同为 `animeko-enhanced`，RSA 4096，有效期至 2054 年。

```
certificate SHA-256: 29:D1:9F:00:63:EE:01:0C:71:F7:A4:A6:09:69:39:68:2E:CD:A1:73:95:0C:D2:7C:67:AA:7B:C6:EA:A3:7A:BC
```

这样做满足三点：

1. **与原版不同签名**：原版 Animeko 用官方密钥签名，本密钥与之无关，因此增强版可以和原版同时安装、互不覆盖。
2. **增强版之间同签名**：所有增强版 APK 都由这把密钥签署，`versionCode` 相同或更高时可直接覆盖安装升级旧版本，不需要先卸载（不丢数据）。
3. **私钥不外泄**：仓库历史里没有任何私钥，只有维护者能在 Actions 中读取 Secret。

需要换密钥时：重新 `keytool -genkeypair` 生成一份，更新同名 Secret 即可（换密钥后必须先卸载再装新包，签名不一致无法覆盖）。
