# 正式版签名与发布

`v0.3.10` 及更早的公开 APK 使用本机 Android 调试证书签名（证书 SHA-256 `51e3846e…f56fa7fd`）。从 `v0.3.29` 起改用正式发行密钥 `xq-release.jks`（证书 SHA-256 `5260fa33…14b31225d`），并通过 Android APK Signature Scheme v3 的 Proof-of-Rotation 保留旧证书到新证书的轮换链，避免老用户无法覆盖升级。

`debug-to-release.lineage` 是这两张证书的公开轮换证明，必须随仓库保存；它不包含私钥。正式发行私钥 `xq-release.jks`、本机 `~/.android/debug.keystore` 和 `local.properties` 的口令不提交仓库。

## 以后构建正式 APK

1. `gradle :app:assembleDebug --offline` 得到的调试签名 APK 不再作为正式发行物；`gradle :app:assembleRelease --offline` 的 `app-release.apk` 只是新密钥的基础签名，也不能直接上传。
2. 用 Build-Tools 的 `apksigner sign` 给 release APK 加上轮换链和两个 signer：最新 signer 用 `xq-release.jks`，`--next-signer` 用 `~/.android/debug.keystore`（alias `androiddebugkey`），同时传 `--lineage docs/debug-to-release.lineage --rotation-min-sdk-version 28`。
3. 结果必须同时通过以下检查后才可上传为 `xq-assist-<版本>.apk`：
   - `apksigner verify --verbose --print-certs <apk>`：v2、v3 都 `true`；
   - `apksigner verify --min-sdk-version 26 --max-sdk-version 27 --print-certs <apk>`：显示旧调试证书（Android 8.x 的兼容签名）；
   - `apksigner verify --min-sdk-version 34 --max-sdk-version 35 --print-certs <apk>`：显示新正式证书（Android 9+ 的轮换签名）；
   - `zipalign -c 4 <apk>` 退出码 0，`aapt2 dump badging` 的包名/版本/versionCode 正确。
4. 算最终（重新签名后的）APK 的 SHA-256，写 `<apk名>.sha256`，格式是 `<64位小写hash>  <apk文件名>`。GitHub Release tag 用 `v<versionName>`，资产名用 `xq-assist-<versionName>.apk`，应用内更新会取 `/releases/latest` 下的 `.apk` 和 `.sha256`。

`v0.3.29` 成品在 `tools/tmp/rel0329/`，SHA-256 为 `38974fe004b859bc6c54ab2ef8cd5255cdbee325deac11dac344095c79423db3`。
