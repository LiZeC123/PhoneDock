# PhoneDock —— PC 端常用目标。所有目标都先 source scripts/env.sh（沙箱缓存重定向）。
# 真机操作（install / 启动 / 截图 / 仪器化测试）不在这里，由用户手动执行。

SHELL := /bin/bash
ENV := source scripts/env.sh

.PHONY: help env-check build test lint release apk sign-key install clean clean-cache

help:
	@echo "make env-check   检查沙箱环境变量与缓存可写"
	@echo "make build       clean + assembleDebug + 单元测试"
	@echo "make test        单元测试"
	@echo "make lint        lintDebug"
	@echo "make release     assembleRelease（有 keystore 则自动签名）"
	@echo "make sign-key    生成自用发布签名 keystore/phonedock.jks"
	@echo "make apk         打 release APK（需先 make sign-key）"
	@echo "make install     安装 debug APK 到已连接设备（需人工确认）"
	@echo "make clean       gradle clean"
	@echo "make clean-cache 删除项目内 .cache（下次构建重新下载）"

env-check:
	$(ENV) && \
	echo "GRADLE_USER_HOME=$$GRADLE_USER_HOME" && \
	echo "ANDROID_USER_HOME=$$ANDROID_USER_HOME" && \
	echo "ANDROID_HOME=$$ANDROID_HOME" && \
	touch "$$GRADLE_USER_HOME/.write-test" && rm "$$GRADLE_USER_HOME/.write-test" && \
	echo "cache writable: ok"

build:
	$(ENV) && ./gradlew clean :app:assembleDebug :app:testDebugUnitTest --console=plain

test:
	$(ENV) && ./gradlew :app:testDebugUnitTest --console=plain

lint:
	$(ENV) && ./gradlew :app:lintDebug --console=plain

release:
	$(ENV) && ./gradlew :app:assembleRelease --console=plain

sign-key:
	./scripts/make-keystore.sh

apk: sign-key
	$(ENV) && ./gradlew :app:assembleRelease --console=plain

install:
	$(ENV) && adb install -r app/build/outputs/apk/debug/app-debug.apk

clean:
	$(ENV) && ./gradlew clean --console=plain

clean-cache:
	$(ENV) && (./gradlew --stop --console=plain >/dev/null 2>&1 || true)
	rm -rf .cache
	@echo ".cache 已清空，下次构建会重新下载依赖（约 1.1GB）"
