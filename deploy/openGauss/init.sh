#!/usr/bin/env bash
# 镜像已创建普通账号。只在首次初始化时通过容器内本地连接分配业务库。
gsql -d postgres -v ON_ERROR_STOP=1 --set db="$ASTRA_DATABASE" --set owner="$GS_USERNAME" <<'SQL'
CREATE DATABASE :"db" OWNER :"owner" DBCOMPATIBILITY = 'A';
SQL
