---
name: diagnose-bili-audio-download
description: 排查哔哩听单已导入目录但音频下载失败，尤其是 B 站暂未提供独立音轨、playurl 成功却缺少 dash.audio 时，区分完整 MP4、充电试看和音轨提取失败。
---

1. 用 adb devices -l 确认目标手机。查看 AudioTransfer 日志和剩余空间。通过 run-as com.biliaudio.app 只读检查 files/library/<BV号>/source.json，按 pages 中的 page 获取 cid，核对同目录音频和临时文件。
2. 对照 BilibiliClient.audioInfo 和 downloadAudio。在手机上用 curl 请求 https://api.bilibili.com/x/player/playurl?fnval=16&bvid=<BV号>&cid=<cid>，将 URL 作为一个带引号的参数，沿用应用的 Referer 和 User-Agent。匿名请求与应用登录态可能不同。保留响应码、format、dash.audio 的数量与 codecs、durl 的数量和大小。避免记录 Cookie 或带签名的媒体地址。
3. 若 code 为 0、dash.audio 为空且 durl 提供 MP4，抽查其他分 P 和一条能下载的对照。对单文件 MP4，先比较 pages[].duration × 1000、playurl.data.timelength 和 durl[0].length，单位统一为毫秒。实测 timelength 仍显示完整时长时，durl 可能只含 70 分钟试看。多段响应要先核对各段总长，不能用首段推断试看。
4. 若单文件明显偏短，核对 source.json 中 is_upower_exclusive、is_upower_preview、is_upower_play 和应用当前登录态的实际响应。缓存的专属标记不能单独证明当前权限。对照 BilibiliClient.checkStreamLength 的 4 秒容差，通过 TransferService 重试一次，检查 AudioTransfer 是否在准备下载时提示试看，目录中应无新增视频或残缺 M4A。缺少长度字段时保留提取后的时长校验。
5. 对可访问的 HTTPS 媒体地址，用 curl -r 0-524287 --max-filesize 524288 读取头部。按 MP4 box 大小检查 moov 是否读全，必要时在有限预算内同步扩大范围和大小上限。曾遇到 moov 超过 2 MiB，前 512 KiB 看不到音轨。检查 soun 和 mp4a 标记，优先用媒体解析器确认编码。头部缺标记时不能断定无音频。
6. 用完整的短 MP4 样本独立验证下载和提取。用 MediaExtractor 确认输出只含音轨，核对时长并检查临时文件清理。静音启动 MediaPlayer 后限时轮询播放位置，确认进度增长。样本通过不能证明受限书籍可完整下载。
7. 分别报告接口返回、媒体可读性和实际提取结果。头部标记只支持存在音轨的判断。确认 AAC 编码、成功封装 M4A 和应用内播放需各自验证。
