# 参与贡献（Contributing）

欢迎提交 Issue 与 Pull Request 一起完善 PetNest AIoT！

## 开发环境要求

- JDK 17 与 Maven 3.9+
- Node.js 22+
- Python 3.12+（用于运行演示数据种子单元测试）
- Docker 与 Docker Compose（可选，用于全栈容器验证）

## 提交前本地检查

提交 Pull Request 前，请从项目根目录确认以下检查通过：

```powershell
mvn -s petnest-server/.mvn/settings.xml -B -ntp -f petnest-server/pom.xml verify
npm --prefix petnest-admin run build
npm --prefix petnest-mini run build:h5
npm --prefix petnest-mini run build:mp-weixin
npm --prefix petnest-iot-simulator test
python -B -m unittest discover -s scripts/demo-data -p "test_*.py" -v
```

## 变更约定

1. **数据库迁移**：禁止修改已发布的 Flyway 脚本（`V1`–`V21`）；表结构变更请按递增版本号新增独立迁移文件，并兼容 H2 与 MySQL 8。
2. **权限与安全**：不得弱化后端 RBAC 校验、主人跨账号 `404` 隔离或写操作 `Idempotency-Key` 幂等保障。
3. **禁止提交机密**：严禁将 `.env`、数据库密码、AI/OSS/微信/华为云凭据、会话令牌或本地测试日志提交到仓库。
4. **Commit 风格**：建议使用清晰的约定式提交信息（如 `feat:`、`fix:`、`docs:`、`refactor:`、`test:`、`chore:`）。
