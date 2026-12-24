# Перед публичным выпуском BlueVoice TTS

Официальные источники:
- https://github.com/maxmelichov/BlueTTS
- https://github.com/maxmelichov/MamboTTS
- https://huggingface.co/notmax123/BlueV3-onnx
- https://huggingface.co/notmax123/BlueV3-onnx/blob/e9fbcd90b01e0f265c176ce00533bb14fc329944/LICENSES.md
- https://huggingface.co/notmax123/BlueV3-onnx/blob/e9fbcd90b01e0f265c176ce00533bb14fc329944/LICENSE.OpenRAIL-M

BlueTTS и настольная MamboTTS от Max Melichov. Собственная Android-оболочка не делает AniWorlds автором исходной модели. Код/основные веса MIT с отдельными исключениями: декодер производный от Supertonic-3, BigScience OpenRAIL-M (сохранить текст и обязательные ограничения использования); голоса LibriTTS-R CC BY 4.0 (атрибуция); фронтенды и словари под отдельными лицензиями, в т.ч. Apache-2.0/BSD/CC BY-SA для фактически используемых файлов. Нельзя описывать весь набор как безусловно MIT. Сборка не содержит весов, загружает закреплённый официальный набор. Лицензии уже включены в assets/legal. Перед публикацией подтвердить полный перечень фактически распространяемых зависимостей, доступность лицензий пользователю и применимость ограничений. Саид согласовал MIT для оригинальной Android-оболочки и бесплатное распространение. Модель не включается в выпуск; пользователи получают её напрямую от upstream и обязаны соблюдать её условия.
