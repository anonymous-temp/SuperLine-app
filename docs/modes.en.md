# Ask and Autonomous

[简体中文](modes.md) | English

When Mika works for you, the mode decides which steps it checks with you first. There is one global switch: "Autonomous mode" (自主模式) in Settings › Task running (任务运行), in the Preferences group. Off means Ask, on means Autonomous.

| Mode | Behavior |
|---|---|
| **Ask** (default) | Two kinds of step are confirmed with you first. One is the step that spends money: placing or submitting an order, or a confirm/submit while the page shows an amount due; the card says where, what and how much. The other is a few tool actions that happen off screen and can't be taken back, such as placing, answering or hanging up a call, sending an SMS, deleting SMS / call log entries / contacts / calendar events, uninstalling an app or clearing its data, and saving images, audio or video to the gallery or media library (asking before saving can be turned off in the matching setting). The card says what will be done, and you can approve just this once or decline. The payment itself is done by you. Sending messages, posting, submitting forms, deleting and changing settings by tapping in apps are not asked about; they are just done. |
| **Autonomous** | Does not ask even before paying or before the actions above. The spacing between items in batch jobs still applies. |

- The switch applies to all tasks from then on; if a running task switches from Ask to Autonomous, these are no longer asked about from the next step.
- In both modes Mika asks you to take over for things only you should do, like logging in, verification codes and payment passwords. It also asks when information is missing or only you can decide (e.g. which of two contacts with the same name).
- For tasks that run while you are away, such as scheduled tasks, Ask mode does not wait at a step that would be asked about: it skips it and tells you plainly which step was not done. Everything else is completed as usual.

You are responsible for actions you approve, and for actions Mika takes on your behalf in Autonomous mode. For anything important, use Ask mode and check the results; see the [disclaimer](disclaimer.en.md).
