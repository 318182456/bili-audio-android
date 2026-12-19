---
name: verify-reader3-caption-alignment
description: 在哔哩听单接入或排查 Reader3 原著字幕时，验证取正文是否移动阅读进度，估算有声书与相邻原著章节的字幕匹配覆盖率，核对人名、跨章错位及播放器实际匹配条数。
---

## 确认服务器行为

1. 在授权站点核对前端实际使用的 API 前缀和字段。已验证的版本使用 /reader3/，页面的 #/ 不属于接口路径。凭据只通过受保护的运行时输入发送给指定 HTTPS 服务。关闭跨站重定向，避免记录请求 URL、令牌、书架和正文。
2. 用 GET getBookshelf?refresh=0 核对书名、作者和 bookUrl。先记录目标书的 durChapterIndex、durChapterTitle、durChapterPos 和 durChapterTime。用 POST getChapterList 传入 url 和 refresh=0，从返回项读取 title 与 index。以真实 index 请求正文，集号、章号与索引可能不同。
3. 普通 POST getBookContent 实测会更新阅读进度。已验证的缓存模式使用 JSON 请求体 `{"url":"<bookUrl>","index":<index>,"cache":1}`。先取当前章，复查书架各字段，再取相邻章并复查。若发生变化，停止批量请求并告知用户。先确认用户是否正在阅读，不要用旧快照覆盖新的阅读行为。回到同一章不能证明恢复了章内位置。不要假设其他部署的缓存行为相同。

## 估算原文可用范围

1. 在授权调试设备上通过 run-as 读取目标分 P 的 cues 和 starts，在内存中处理。按原始毫秒起点将字幕划入左闭右开的每集区间。通过集名及特征句找候选章节，分别比较仅该章和前一章到后两章拼接后的结果。不要给全书套用固定集号偏移。
2. 仅在匹配副本里保留汉字、英文字母和数字。记录每条非空字幕在拼接字符串中的起止偏移。使用 Python difflib.SequenceMatcher(None, audioText, novelText, autojunk=False) 的 get_matching_blocks()，按顺序保留长度至少 5 的匹配块。
3. 两个相邻块在两侧文本里的间隔均为 0 到 9 字且间隔长度差最多 3 字时合并。计算完全落在合并区间内的字幕条数除以非空字幕总条数。空集单独报告。该指标包含短缺口，不能当作逐字正确率或音频同步精度。
4. 抽查跨章、片头、改编和人名纠错处，尤其核对高频同音写法是否与原著一致。另见 verify-caption-names。保留原始字幕时间轴，对未可靠匹配的内容回退到原字幕。区分离线估算、应用实际接入与真机播放验证。

## 核验已安装播放器的原著字幕

1. 对照 ReaderNovel.locate、window 和 NovelAlignment.align。生产算法取两侧唯一的连续五字符匹配，按原著位置选择递增序列。上面的 SequenceMatcher 只用于估算。先在仓库根目录跑回归，检查跨章、无关正文回退、标点、错名、起止时间和按集名定位。

```bash
source ~/.profile
set -e
gradle --offline :app:assembleDebug
classes=app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes
sdk=$ANDROID_HOME/platforms/android-35/android.jar
mkdir -p app/build/novtest
javac -cp "$classes:$sdk" -d app/build/novtest tests/NovelAlignmentTest.java
java -cp "app/build/novtest:$classes:$sdk" com.biliaudio.app.NovelAlignmentTest
```

2. 对同一集分开记录三个结果：离线估算、原始 cues 调用 Java 对齐的结果、播放器显示的采用条数。PlaybackService.loadNovel 接收 AudioFiles.formatCaptions 处理后的条目。断句合并可改变分母。一次实测原始数据采用 174/194 条，同集实际播放采用 153/169 条。对照分母时固定分 P、分集、切点和字幕版本。
3. 真机先确认关联书名、作者和集号。目录已保存时，正文窗口可能还没下载完。等播放页从匹配提示变为采用条数或回退原因，再检查高亮文字和目标媒体会话中的标点、人名。校验原字幕文件摘要和阅读站进度。检查私有文件时只核对存在性和必要元数据，勿输出令牌或正文缓存。
