# pdf2epson
Android から Epson プリンタへ PDF を原寸 (100%) で直接送る IPP 印刷アプリ。

main への push で GitHub Actions がビルドし、Releases に APK を公開する。アプリは起動時に最新の Release を確認する。

必要な Secrets: `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD` (キーの別名は `pdf2epson`)。
更新には毎回同じ署名鍵が必要。鍵はコミットせず、必ず控えを保管すること。
