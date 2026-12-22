# RC1 本地签名与摘要演练

在本机 Unix Docker 套接字上使用已缓存的 Registry 3、Cosign v3.1.7 和单平台 OCI 镜像。本次统一候选由传统 Docker builder 构建并标注完整 Git 提交，避免使用当前 builder 不支持的 `--provenance` 参数。正式流水线仍须另外生成和验证构建来源证明。

```sh
python3 -B dev/check-signature.py --image "$IMAGE" \
  --registry docker.1ms.run/library/registry:3 \
  --cosign ghcr.nju.edu.cn/sigstore/cosign/cosign:v3.1.7 \
  --output-dir docs/production-readiness/evidence/rc1/signature
```

镜像参数可指定受控缓存中的等效引用，运行时按本地镜像 ID 固定。输出目录必须尚不存在。脚本只向临时回环注册表推送，自行核对响应头、原始清单及本地镜像的 SHA-256。Cosign 和注册表共享网络命名空间，按不可变摘要签名后验签，错误公钥必须出现预期的签名阈值拒绝。通过 OCI 引用接口或其兼容索引取得签名附件，复核签名清单、主体和签名包摘要。

成功后保留 `signature.json`、`validation.pub`、`manifest.json`、`bundle.json`。后三个文件的 SHA-256 分别对应报告的 publicKeyDigest、signatureManifestDigest、bundleDigest。签名清单的 subject.digest 应与镜像摘要相同。一次性密钥在专用临时卷生成，临时注册表、别名和卷在退出时清理。中断后检查是否残留以 rc1-sign- 开头的容器和卷，核实归属后再清理。

该演练将透明日志与时间戳阈值设为零。生产仍需经批准的密钥托管、可信签名策略、不可变注册表、来源证明与发布授权。保留的临时公钥仅用于验证本次演练。

## 统一候选验证结果

2026-12-22 UTC 对 `ai-capability-platform:0.3.0-rc1-6ad0dda` 执行上述验证，镜像摘要为 `sha256:034d26ddf87d5a789acea3f48d356b57388c4a412b1da1441449cb4c29dae809`，签名 manifest digest 为 `sha256:9609760d8ec429e8fe7d8b434567c274afb46e19066ca4c65d1313e871de8a38`。正向验签退出 0，错误公钥退出 1，subject.digest 与镜像摘要一致，bundle 摘要为 `sha256:4fb2718f0814934d74e445f3ce2d63b824d877513b71878691f7187143f67ca3`。完整记录见 [signature.json](evidence/rc1/signature/signature.json)。
