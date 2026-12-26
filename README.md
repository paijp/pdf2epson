# pdf2epson
Android から Epson プリンタへ PDF を原寸 (100%) で直接送る IPP 印刷アプリ。

main への push で GitHub Actions がビルドし、Releases に APK を公開する。アプリは起動時に最新の Release を確認する。

署名には公開のデバッグ用鍵 `app/debug.keystore` を使う (Secrets は不要)。
この鍵では誰でも同じ署名の APK を作れるため、APK はこのリポジトリの Releases からだけ入手すること。
