# 安全政策（Security Policy）

## 敏感信息与部署边界

- 本仓库默认配置的演示账号（如 `admin / admin123`、`user / user123`）与模拟器路由仅在 `SPRING_PROFILES_ACTIVE=demo` 且独立演示库下启用，**切勿用于生产环境**。
- 生产环境请使用 `SPRING_PROFILES_ACTIVE=prod`，并通过服务端环境变量提供独立的数据库密码、`AUTH_SIGNING_KEY`、微信 `WX_APP_SECRET`、AI API Key、阿里云 OSS 凭据以及华为云 IoTDA AMQP 凭据。
- 请勿在公开 Issue、Pull Request 或日志截图中贴出真实凭据、Bearer 会话令牌或内网连接串。

## 漏洞反馈

如发现鉴权绕过、跨主人数据越权、凭据泄漏或其他安全隐患，请通过仓库维护者的私密联系方式或 GitHub Security Advisory 反馈，并在问题修复前避免公开披露复现细节。
