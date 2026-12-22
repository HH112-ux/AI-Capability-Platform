# RC2 本地签名与摘要演练

本演练在 RC2 统一集成候选镜像 `ai-capability-platform:0.3.0-rc2-e69e052` 上复验本地回环注册表不可变摘要推送与 Cosign 正反向验签。工具与 RC1 相同：`dev/check-signature.py` 使用本机 Unix Docker 套接字、已缓存的 Registry 3、Cosign v3.1.7 和单平台 OCI 镜像，只向临时回环注册表推送，不访问生产注册表，不写入正式签名信任根。

```sh
python3 -B dev/check-signature.py --image ai-capability-platform:0.3.0-rc2-e69e052 \
  --registry docker.1ms.run/library/registry:3 \
  --cosign ghcr.nju.edu.cn/sigstore/cosign/cosign:v3.1.7 \
  --output-dir /tmp/rc2-signature-evidence
```

输出目录必须尚不存在。脚本核对回环注册表返回的 manifest digest 与本地镜像 ID 一致，按不可变摘要签名后以正确公钥正向验签、以错误公钥负向验签，并通过 OCI referrers 或兼容索引核对签名附件、subject.digest 与 bundle 摘要。一次性密钥只在专用临时卷生成，临时注册表、别名与卷在退出时清理。证据目录仅保留公钥、bundle、签名清单与 `signature.json`。

## RC2 候选验证结果

2026-12-22T04:19:54Z（报告字段 `2026-12-22T04:19:54.039503+00:00`）对镜像 `ai-capability-platform:0.3.0-rc2-e69e052` 执行验证，镜像摘要为 `sha256:a9d83141b97e8b067679079540fb5ab305979e1a6676830f2ddf7195492d1708`，OCI revision 为 `e69e052df24dd71ab69b1772ff5bf20c92c6031a`。

| 项目 | 结果 |
|---|---|
| 正向验签 | 退出 0，`verifiedClaims[0].critical.image.docker-manifest-digest` 与镜像摘要一致 |
| 负向验签 | 错误公钥退出 1，符合预期阈值拒绝 |
| 签名 manifest digest | `sha256:683432d5055610e29c9a4035a9d32d14e1ddc718100966a110d63ccd5db4a99b` |
| bundle 摘要（DSSE envelope） | `sha256:0783de2867501e7dbb9bf7b245aa35da79cc04b4014c4b30f95e11ad0f07f411` |
| 公钥摘要 | `sha256:0f0cdf0ea01d6a104ace970c877a1d8b8ecb030687b9ca6cb6c06b43349b20b1` |
| 工具镜像 | Cosign `sha256:14c59b6bf8c81a92558aef3628978860e0ca4997797cff8d1bb363d61266134d`，Registry `sha256:5899cc96578f6bebce9d7cf8a910ced5f15b42ca5914544d2552ba8e89cfb92a` |
| 策略阈值 | `rekorThreshold: 0`，`timestampThreshold: 0`，`validationOnly: true`，`productionReleaseAuthorized: false` |

完整记录见 [signature.json](evidence/rc2/signature/signature.json)；`validation.pub`、`manifest.json`、`bundle.json` 的 SHA-256 分别对应报告中的 publicKeyDigest、signatureManifestDigest 与 bundleDigest。

## 边界

本次仅为本地工程候选验签演练，使用一次性本地密钥并将透明日志与时间戳阈值设为零，不是 `v0.3.0` 官方发布签名。`v0.3.0` 以开源源码与 GitHub Release 发布，未推送官方容器镜像；部署方用于生产时仍需按自身批准的 KMS/HSM 或 keyless 策略完成不可变摘要、正式签名、透明日志或离线信任策略与验签。
