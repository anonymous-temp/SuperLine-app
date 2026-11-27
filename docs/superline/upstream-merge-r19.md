# Super-Line upstream integration

The merge uses Mika upstream commit `0a4ceeaf` and Super-Line `1836fad1` (fork point `fa7375bc`). The upstream source layout contains the rewritten chat, task assembly, voice catalog, MCP preset catalog, Teach summarization, secure HTML export, settings search, scheduled execution windows, and Vietnamese resources.

## The patient conversation

| Feature | Integration |
| --- | --- |
| Front desk | The general chat uses the upstream front desk. The patient conversation continues through its managed runtime, which binds authentication, medical tools and replies to the selected conversation. Delegated phone work uses the upstream task executor. |
| Progress and picture-in-picture | The patient conversation follows the current delegated run through the existing live steps and small window. The ordinary chat uses the upstream progress tray and task-linked preview. |
| Questions and confirmations | The ordinary chat uses the upstream cards. The patient conversation renders upstream task input, takeover and approval cards for its delegated run alongside the managed native confirmation card and records. Phone tasks receive confirmation privileges only for attended local runs. |
| Voice calls | The patient header opens the upstream in-app call page and uses its standard listen/think/speak pipeline. The think step calls the managed patient runtime and returns only the reply linked to the submitted utterance. The regular in-app call retains the upstream standard and realtime choices. |
| Reply playback | Patient reply actions use the selected upstream TTS model and player when configured. Installations with no selected model retain device speech. |
| Settings and sidebar | The upstream settings search remains available. The sidebar uses the upstream layout with sections for the patient's scoped transcripts and accessible patient pages. |

The voice catalog configures the listen and speak engines for standard calls. A patient call can also listen through the installation's company speech-recognition service when it is selected. The patient call uses the same managed turn and native confirmation path as typing into the patient conversation. This preserves the patient model, tools and memory scope.

## Installation and delivery

Keep the R18 installation enrollment path and build the managed app with the same authenticated origin and installation identity. The DeepSeek proxy retains preset capabilities and the managed read connection retains GET retry. The runtime carries the original phone instruction through delegation and refuses additional actions during closeout when it already has enough information to write the answer. The existing scoped WebView still owns the memory ring route.
