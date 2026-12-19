---
name: diagnose-book-resume
description: 排查哔哩听单切书后上次收听记录消失、选集定位错误、续播从头开始或听完清理后缺少分 P。适用于核对旧版进度与按书记录。
---

1. 对照 DESIGN.md。在获准调试的手机上，用 adb shell run-as com.biliaudio.app 只读核对 shared_prefs/playback.xml 中的 last_bvid、last_cid、每本书的 BV号.last_cid 和 BV号.cid。最后一项保存分 P 原音频毫秒位置。catalog.xml 的 page_ 键记录下载页选项，listening_history.xml 记录连续收听和完成状态，两者都不能确定最后一次播放位置。只查看相关键，避免保存用户记录。
2. 用 files/library 下对应书的 source.json 将 cid 映射到分 P，分别检查 M4A、分析 JSON 和听完清理设置。即使分析文件与进度仍在，音频也可能已清理。仅凭音频缺失不能确定删除原因。
3. 追踪 PlaybackService.savePosition 和 lastForBook。旧版只存全局最近一本书和各分 P 的位置。首次切书时保留原全局书目的 cid。缺少书级记录和时间戳时，当前实现回退到目录中最靠后且有位置和音频的分 P。回听过较早章节时这种推断可能不准。
4. 通过 AudioLibrary.segments 的起止区间将原音频位置映射到剧集。集内时间等于原位置减该集起点，跳过片头时不重复扣减。对照 MainActivity.renderEpisodes 的选中书籍、筛选条件和高亮项。当前播放与正在浏览的书不同时，使用浏览书籍自己的记录。
5. 在真机保持一本书播放，切换到另一册已有进度的书，核对标题、上次听到的集号、集内时间、列表定位与高亮，并确认后台播放未被切换。区分查看记录与实际续播验证，点击续播会改变当前播放。若需安装，先检查 TransferService 和用户当前播放状态。
