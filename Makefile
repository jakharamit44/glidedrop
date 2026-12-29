.PHONY: all test test-rust test-macos test-kmp build-rust build-macos build-web fetch-core package-core clean

SHELL := /usr/bin/env bash

all: test

test: test-rust test-macos test-kmp

test-rust:
	@if [ -f Cargo.toml ]; then \
		cargo test && cargo clippy --all-targets -- -D warnings; \
	else \
		echo "[!] Skipping Rust tests (public Open-Core checkout without Cargo workspace)."; \
	fi

test-macos:
	bash -n apps/macos/Scripts/glidedrop.sh apps/macos/Scripts/build.sh scripts/fetch-core.sh scripts/build-release.sh
	@if [ -f scripts/package-core.sh ]; then bash -n scripts/package-core.sh; fi
	@TMP_BIN="$$(mktemp "$${TMPDIR:-/tmp}/glidedrop-daemon-check.XXXXXX")"; \
	trap 'rm -f "$$TMP_BIN"' EXIT; \
	xcrun swiftc -warnings-as-errors -O -framework Quartz apps/macos/Sources/glidedrop-daemon.swift apps/macos/Sources/ProtocolPickerSheet.swift apps/macos/Sources/BrowserShareMac.swift apps/macos/Sources/AppUpdateMac.swift apps/macos/Sources/FileExplorerMac.swift apps/macos/Sources/SettingsMac.swift -o "$$TMP_BIN"
	xcrun swiftc -application-extension -typecheck -module-name GlideDropShare -framework AppKit -framework Foundation -framework UniformTypeIdentifiers apps/macos/ShareExtension/ShareViewController.swift
	PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s apps/macos/Tests -p "test_*.py" -v

test-kmp:
	cd apps/kmp && ./gradlew :shared:desktopTest :app:testDebugUnitTest

build-rust:
	cargo build --release -p glidedrop-transport

fetch-core:
	./scripts/fetch-core.sh

package-core:
	@if [ -x ./scripts/package-core.sh ]; then \
		./scripts/package-core.sh; \
	else \
		echo "[-] package-core.sh not present in public checkout. Run 'make fetch-core' instead." >&2; \
		exit 1; \
	fi

build-macos:
	MACOSX_DEPLOYMENT_TARGET=13.0 ./apps/macos/Scripts/build.sh

build-web:
	cd apps/web && npm run build


clean:
	rm -rf target release GlideDrop.app
	cd apps/kmp && ./gradlew clean || true
