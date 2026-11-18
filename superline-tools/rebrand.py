#!/usr/bin/env python3
"""Apply the product vocabulary to the resource keys in MAP's M1 index."""

import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
RES = ROOT / "app/src/main/res"
BRAND = re.compile(r"(?i)mika|мика|میکا")
ELEMENT = re.compile(
    r'(<(string|plurals|string-array)\b[^>]*\bname="([^"]+)"[^>]*>)(.*?)(</\2>)',
    re.DOTALL,
)
ASSISTANT_PREFIXES = ("personal_", "call_helper_")
PRIVACY = {
    "values": "Super-Line forwards model requests through its server using your device authorization. Conversation memory in this version is stored on this device.",
    "values-zh": "Super-Line 使用本机授权，经服务端转发模型请求。此版本的对话记忆保存在本机。",
    "values-b+zh+Hant": "Super-Line 使用本機授權，經伺服器轉送模型請求。此版本的對話記憶儲存在本機。",
    "values-ar": "يمرّر Super-Line طلبات النموذج عبر خادمه باستخدام تفويض جهازك. تُحفظ ذاكرة المحادثات في هذا الإصدار على الجهاز.",
    "values-es": "Super-Line envía las solicitudes al modelo a través de su servidor con la autorización de tu dispositivo. En esta versión, la memoria de las conversaciones se guarda en el dispositivo.",
    "values-fa": "Super-Line درخواست‌های مدل را با مجوز دستگاه شما از طریق سرور خود ارسال می‌کند. حافظهٔ گفت‌وگو در این نسخه روی دستگاه ذخیره می‌شود.",
    "values-in": "Super-Line meneruskan permintaan model melalui servernya dengan otorisasi perangkat Anda. Memori percakapan versi ini disimpan di perangkat.",
    "values-ja": "Super-Line は端末の認証情報を使ってサーバー経由でモデルにリクエストを送ります。このバージョンの会話の記憶は端末に保存されます。",
    "values-ko": "Super-Line은 기기 인증으로 서버를 통해 모델 요청을 전달합니다. 이 버전의 대화 기억은 기기에 저장됩니다.",
    "values-pt": "O Super-Line encaminha as solicitações ao modelo pelo servidor com a autorização do seu dispositivo. Nesta versão, a memória de conversas é armazenada no dispositivo.",
    "values-ru": "Super-Line пересылает запросы к модели через свой сервер с авторизацией устройства. В этой версии память бесед хранится на устройстве.",
}
UPSTREAM_URL = re.compile(r"https://github\.com/wangzan101/mika[^\s<]*", re.IGNORECASE)


def indexed_keys():
    index = ROOT.joinpath("superline-docs/MAP.md").read_text().split("## M1 附录一", 1)[1]
    index = index.split("## M1 附录二", 1)[0]
    keys = {}
    for line in index.splitlines():
        if line.startswith("### strings"):
            current = keys.setdefault(line[4:], set())
        elif match := re.match(r"\| `([^\x60]+)` \|", line):
            current.add(match[1])
    return keys


def update(path, keys):
    def replace(match):
        opening, _, key, value, closing = match.groups()
        if key == "about_data_note":
            value = PRIVACY[path.parent.name]
        else:
            if key in keys:
                brand = "小茵" if key.startswith(ASSISTANT_PREFIXES) else "Super-Line"
                value = UPSTREAM_URL.sub("https://github.com", value)
                value = BRAND.sub(brand, value)
                if key.startswith("browser_login_for_"):
                    value = value.replace("小茵", "Super-Line")
            value = value.replace("\u6f14\u793a", "示例")
        return opening + value + closing

    original = path.read_text()
    updated = ELEMENT.sub(replace, original)
    if updated != original:
        path.write_text(updated)


def main():
    keys = indexed_keys()
    for path in sorted(RES.glob("values*/strings*.xml")):
        update(path, keys.get(path.name, set()))


if __name__ == "__main__":
    main()
