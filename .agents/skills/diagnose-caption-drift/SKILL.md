---
name: diagnose-caption-drift
description: 排查哔哩听单字幕高亮比声音快或慢、越往后偏差越大、切集后不同步、同一句被拆开高亮或词语被截断。用真机音频停顿估算每集 B 站 AI 字幕时间偏差，区分字幕源、播放定位与界面刷新。
---

1. 对照 DESIGN.md。通过 adb shell dumpsys media_session 仅取目标应用的集号、position、speed 和 updated。用 run-as 读取播放记录中的作品和 cid，核对音频、字幕来源、切点与跳过设置。界面显示集内时间，字幕使用原分 P 时间，应加回 segment.start() 一次。跳过片头改变播放位置，不能重复扣除片头。蓝牙延时统计无法单独确定字幕偏差。
2. 在调试手机上用同包名的临时 Java 检查类，编译成 DEX，使用 run-as 和 app_process 加载检查类与目标 APK。复用 AudioFiles.decode 和 PauseDetector，按原始音频时间记录静音区间。可在临时测试副本中输出 pauses 或用反射读取私有检测器。只保留 cue 和 pause 的毫秒起止时间，检查结束后清理临时文件。复测新代码时确认加载的是新编译的类。
3. 逐集比较相邻字幕间隔至少 300 毫秒的下一句起点与附近静音结束点。偏差取静音结束时间减字幕起点，负值表示字幕应提前。若只搜最近的停顿，超过一秒的漂移可能被误配到其他语句。对照 CaptionText.timingOffset，在正负 3 秒内每 20 毫秒统计一档，每个字幕间隔对每档最多投一票。检查主峰、其他竞争峰和有效样本数，支持不足时不校正。
4. 用同一分 P 的首集、中间集和末集回放采集的时间数据，核对方向和变化幅度。实测相邻剧集可从字幕略早逐渐变成落后超过一秒。不要将单集偏差直接套用到整本书。播放时对齐后再调用 CaptionText.forPlayback，避免先按错误时间拆句。保持原始字幕、切点和导出时间不变。
5. 用宿主 JDK 在 debug Java 类路径运行 tests/CaptionTimingTest.java，验证提前、延后、超过一秒、弱证据和离群点。联测 tests/EpisodeSkipTest.java。检查 CaptionScrubber.nextUpdateDelay 是否根据下一句时间与倍速调度。区分时间数据回放、真机代码运行和安装后的听感验证。若仍有下载或本机转写，安装前先说明中断影响。

## 同一句分开高亮

1. 查看播放页截图，对照高亮背景和相邻文字。同一高亮区域内折行由 CaptionScrubber 的行宽和排版控制。若一个词的前半段高亮、后半段落在下一条，核对原始 cue 是否完整，再检查 CaptionText.splitAtPauses。
2. 用整集时间数据求出校正量，将其加到原始 cue 起止时间。静音区间已经在音频时间轴上，保持原值。截取问题句及邻近 cue 和静音区间，传给 CaptionText.forPlayback。只用单句重新估算偏差会因样本不足得到零，可能无法复现。
3. 对照 PHRASE_PAUSE_MS 和 MAX_LENGTH。验证短停顿不会拆开无标点的短句，同时覆盖句末标点、长停顿和集号报幕。检查高亮条目数量、拼接文本与起止时间。导出使用独立的格式化入口，保持原有行为。
4. 用宿主 JDK 运行 tests/CaptionPhraseTest.java 后，将测试类单独编译为 DEX，用 adb shell pm path com.biliaudio.app 取得已安装 APK 路径。将测试 JAR 和该 APK 依次加入 CLASSPATH，用 app_process /system/bin com.biliaudio.app.CaptionPhraseTest 复测，避免测试包内混入业务类。中文 BreakIterator 的分词边界可能因运行时而异。清理测试 JAR。区分设备代码测试与实际界面回看。

## 长停顿后的人名被划到上一句

1. 如果原始字幕条目末尾包含下一句的主语，复现时保留前文中重复出现的人名、问题条目及紧接的下一条。孤立测试会丢失 CaptionText.recurringTail 的匹配依据和下一条能否合并的条件。
2. 对照停顿长度、按发声时间估算的切点和最短尾段限制。固定保留四个字可能把前一句的动宾短语拆开。仅在下一条可接续、停顿足够长且估算切点附近有前文出现过的短语时，验证是否应将两到四字的主语移至下一条。用 CaptionPhraseTest.checkContinuation 检查前句完整、后句以主语开头，后句起点等于静音结束时间。
3. 设备回看时注意 AudioFiles.formatCaptions 会先发布局部结果。开头字幕已显示时，靠后的句子可能仍在等待整集分析。保留同一段画面供对照，等完整断句结果发布后再核对相邻两条。若用户已继续播放，可查看仍在屏幕上的前文，避免强行回跳。
