# 容器配置目录

这个目录挂载到容器的 `/app/config`。要改默认配置时，把 `application.yml.example` 复制成 `application.yml` 再改，重启容器生效。

数据库连接已经由 `compose.yaml` 的环境变量给出，这里不用再写。完整的配置项见仓库根目录的 `config/application.yml.example`。
