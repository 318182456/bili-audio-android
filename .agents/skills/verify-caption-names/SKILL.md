---
name: verify-caption-names
description: 验证哔哩听单自动字幕人名纠错、同音误替换、集名关联后未生效，以及 D8 单独打包 AudioLibrary$Cue 时缺少 nest host 的问题。适用于安装前用手机 ICU 测试新代码和安装后核对播放字幕。
---

1. 查看 DESIGN.md、CaptionNames 和 PlaybackService.namesFor。核对本书已关联的集名、目标分 P 的字幕来源和设备 API。当前功能使用 Android 10 起的 ICU Transliterator，只处理 B 站 AI 和本机转写。时间或断句异常另见 diagnose-caption-drift。
2. 在仓库根目录构建 debug 类，再用真机 ICU 运行回归用例。若 D8 报 requires its nest host AudioLibrary，给 D8 传入完整 javac 类目录作为 --classpath。只把待测类、内部记录及测试入口打入临时包，避免加载已安装 APK 的旧版逻辑。以下命令适用于当前项目工具链和单台已授权设备。

```bash
source ~/.profile
set -e
gradle --offline :app:assembleDebug
classes=app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes
sdk=$ANDROID_HOME/platforms/android-35/android.jar
tmp=$(mktemp -d)
remote=/data/local/tmp/bili-names-$$.jar
trap 'adb shell rm -f "$remote"; rm -rf "$tmp"' EXIT
javac -cp "$classes:$sdk" -d "$tmp" tests/CaptionNamesTest.java
"$ANDROID_HOME/build-tools/34.0.0/d8" --classpath "$classes" --min-api 29 --lib "$sdk" \
  --output "$tmp/check.jar" "$classes/com/biliaudio/app/CaptionNames.class" \
  "$classes/com/biliaudio/app/AudioLibrary\$Cue.class" "$tmp/com/biliaudio/app/CaptionNamesTest.class"
adb push "$tmp/check.jar" "$remote"
adb shell "chmod 444 $remote && CLASSPATH=$remote app_process /system/bin com.biliaudio.app.CaptionNamesTest"
```

3. 确认输出 CaptionNamesTest passed。真实数据回放时，用同包临时入口读取两行 JSON。通过 adb exec-out run-as com.biliaudio.app cat 依次读取 files/library/<bvid>/episode-titles.json 和同目录 <cid>.json，分别补换行，用 adb shell -T 管道送入 app_process。用 names 的值和完整分 P 的 cues 调用 CaptionNames.infer，再调用 apply。只传单句可能达不到重复次数和人名语境门槛。逐条比较起止时间、替换次数、称谓、普通词及同音歧义，避免保存原文。替换次数不能代表正确率。
4. 安装前后对同一字幕 JSON 比较 SHA-256。获准安装后复核已安装 APK 哈希，使用原收听位置验证播放页和目标应用的 media_session 字幕。区分设备独立测试、播放界面验证和源文件完整性检查。

## 自动归并和跨词误改

用 CaptionNames.learn 对完整分 P 计算候选，检查两个同音写法是否都满足人物动作条件。两者都入选时，验证优势达到三倍的写法能胜出，同时测试频次接近时保持原文。对照 caption_names 中同书、同 cid 的计数，这里统计包含候选的字幕条数，不能把每个词出现的次数当作条数。比较 infer 结果和调用 addBookNames 后的结果，区分自动推断与作品专用规则。称谓也听错时，分别测试缺少称谓、称谓仅出现一次、称谓重复且前文一致、普通名词后面还有其他文字的场景。
