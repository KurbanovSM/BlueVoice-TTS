# Что реально использует bluetts.com/ru (проверка 20 декабря 2026)

Проверен текущий публичный сайт, а не только нативный репозиторий: HTML `/ru/` подключает `/js/browser-tts.js`, который запускает отдельный модульный worker `/js/onnx-web-worker.js`. Файлы JS прочитаны непосредственно с домена. Основная публичная страница подтверждает локальный синтез, WebGPU при наличии и WebAssembly иначе. Облачный сервер не получает текст для демо; он нужен для доставки ресурсов.

## Реальный GPU pipeline

1. Нормализация чисел/дат/кодов → phonemizer → IPA → chunk packer (до 300 идентификаторов с языковыми тегами).
2. Duration predictor и TextEncoder — ONNX Runtime Web **1.23.0** (`ort.webgpu.min.mjs`, загружается с jsDelivr). Для GPU сессии список EP `['webgpu','wasm']`, для CPU `['wasm']`.
3. VectorEstimator — на WebGPU по умолчанию отдельный кастомный движок **Rust + собственные WGSL shaders через wgpu**. Сборка `engine-rs/build.sh` → `js/ve-engine/bluetts_engine.js` + WASM. `RustVe.open()` загружает WASM, вызывает `VeEngine.open(false)`, асинхронно создаёт compute pipelines из `VeEngine.kernelSources()`, затем читает **тот же** `vector_estimator.onnx`; отдельный ONNX Runtime vector-estimator session при успехе не создаётся. Веса остаются в собственной памяти WebGPU, по чанку передаются embedding/style/masks, все итерации и CFG выполняются на этой очереди. Из-за отдельного GPUDevice от ORT финальный latent считывается один раз к vocoder, не на каждом шаге. В комментарии разработчика к `RustVe` приведено 134 dispatch/1 submit против 445 dispatch/28 у ORT; это цифры автора, не измерения на POCO.
4. Vocoder — ONNX Runtime Web; получает нормализованный latent, денормализация уже внутри графа. Затем PCM/peak-limit 0.95/0.1 с стык и WAV.
5. Если Rust backend не загрузился/не прошёл self-check/45 секунд подготовки, worker использует VectorEstimator через ORT WebGPU. При ошибке GPU во время синтеза или потере устройства — переключение на WASM. ORT также старается не читать latent и text embedding с GPU на каждом шаге. `onnx-rewrite.js` выполняет отдельные математически эквивалентные преобразования: устранение CPU-fallback shape операций, precomputation частей vector graph один раз на chunk/step; это отдельный путь от Rust/WGSL. Backend выбирается после проверки реального adapter и warmup/RTF; `backend-policy.js` считает все mobile low-memory, поэтому дополнительный WASM speed probe на таком устройстве отключён, а CPU thread cap снижен до 2. software fallback adapter (SwiftShader) отвергается. Флаг `?engine=ort` отключает Rust vector backend, а `prefer` задаёт auto/webgpu/wasm.

## Весовые файлы и ревизии

Текущий сайт жёстко указывает `notmax123/BlueV3-onnx`, `MODEL_REV = d0a0270e60b96d5066cfe7ebed1f7c2872361c43` (v3.0.1). В worker перечислены графы из `onnx/` после преобразования **1×1 Conv → MatMul**. Это НЕ те же исходные файлы в нашей прежней FP32 smoke-bundle: актуальные размеры действительно отличаются.

| Граф | Размер на сайте, байт | Размер прежнего локального файла, байт |
| --- | ---: | ---: |
| Duration | 1 524 267 | 1 509 423 |
| TextEncoder | 27 951 369 | 27 934 737 |
| VectorEstimator | 256 556 761 | 256 529 676 |
| Vocoder | 101 428 551 | 101 421 247 |

Не утверждать, что старый статический node audit точно описывает веб-версию v3.0.1. Сайт отдельно указывает checksum каждого файла, кэширует по sha256, имя кэша `bluetts-onnx-v3.0.0` сохранено для повторного использования совпадающих файлов. Cache API хранит части по 16 МБ, удаляет старые записи и оставляет память как fallback при нехватке quota. Источник также описывает модель warmup и ранее загруженные файлы.

## Русская фонетика, кеш, ограничения

`js/polyg2p/polyg2p.js` — WASM сборка ядра polyg2p из commit cbb6134 (ядро wheel 0.1.0, согласно worker). Русский обрабатывается **на CPU/WASM в worker**, не в GPU TTS. Полиграф использует `ru_accents.lex`, `ru_yo.lex`, `ru_homographs.lex`, `ru_suffix.lex`, `ru_yo_homographs.lex` плюс `en.lex`, `en.g2p` для латинских слов. Контекстная модель `ru-ctx.g2p` (1 745 692 байт) берётся непосредственно с сайта рядом с WASM; worker отмечает, что native polyg2p имеет её внутри. G2P загружает язык при первом использовании, кеширует lexicon; in-memory memo по ключу язык+текст сбрасывается при размере более 4000 записей. Русский идёт предложениями, G2P немного опережает synthesis. Не переносить Hebrew RenikudPlus GPU путь на русский: это другой языковой движок.

Веб-страница заявляет отсутствие квот/ограничения символов в поле, но worker имеет защиту от чрезмерной длины WAV: `maxClipHours()` 1 ч при low-memory (включая mobile); при `deviceMemory` меньше 8 — max(1, deviceMemory/2) часов; иначе 6 ч. Отказ до синтеза при `text.length > maxClipHours()*3600*25`; также cap фактических PCM frames по размеру WAV 32-bit. Это техническая защита памяти, не суточная квота. Короткий chunk лимит 300 токенов не равен лимиту всего текста.

## Что это значит для Android

Native app до 0.1.3 использует Rust blue-rs/ORT C API (CPU и экспериментальный NNAPI), а не webgpu, не WebView/WASM и не этот hand-written wgpu pipeline. Проверенные checkout: BlueTTS `maxmelichov/BlueTTS` commit `261a785c1080dacf0c264208b6c2bbfa5009278d`, MamboTTS `maxmelichov/MamboTTS` commit `30db70df89c540d646bd829695447003b2392ac5`; локальные checkout не содержат именно путь развёртывания сайта `engine-rs/build.sh`. Однако в MamboTTS подтверждён перенос этого движка: `crates/bluetts-engine/Cargo.toml` прямо указывает происхождение `LightBlue-site`, ветка `bluev3`, `engine-rs/`, и описание того же движка сайта; `crates/bluetts-engine/src/shaders.rs` и `engine.rs` содержат WGSL-ядра и wgpu реализацию, а `blue-rs/src/ve_gpu.rs` — нативную интеграцию. В 0.1.4 переносим этот опубликованный native wgpu код на Android Vulkan; это гораздо конкретнее, чем переключатель NNAPI, но мы не заявляем байтовую идентичность исходников/скомпилированных shaders готовому WASM сайта. Сайт + браузер может использовать WebGPU через драйвер Android/Vulkan, но какой адаптер, какой backend и какая часть реально исполнилась на конкретном POCO X7 Pro неизвестно без чтения его живой диагностики/профиля. Публичный код открывает WebGPU API, не обещает именно конкретный Mali Vulkan driver или NPU. WebGPU compute — графический адаптер, не доказательство NPU.

## Первичные источники

- https://bluetts.com/ru/ — описание, режимы, лицензии.
- https://bluetts.com/js/browser-tts.js — вход, запуск worker, backend states, `engine` options.
- https://bluetts.com/js/onnx-web-worker.js — строки 46–109 (версия/веса), 490–586 (ORT GPU сессии), 1095–1171 (G2P), 1470–1568 (RustVe), 2010–2030 (chunking), 2290–2305 (limits).
- https://bluetts.com/js/backend-policy.js — реальные условия adapter, low-memory/mobile, WASM threads, выбор движка.
- https://bluetts.com/js/onnx-rewrite.js — заявленные в worker rewrite passes.
- https://bluetts.com/js/ve-engine/bluetts_engine.js — модуль, который прямо импортируется текущим worker; проверен фактический wasm-bindgen JS с `export class VeEngine`, вызовами `wasm.veengine_open`, `wasm.veengine_kernelSources`, `wasm.veengine_load`.
- https://bluetts.com/js/polyg2p/polyg2p.js — модуль G2P, который прямо импортируется текущим worker; фактический JS с `export class Polyg2p`, `wasm.polyg2p_addData`.
- https://huggingface.co/notmax123/BlueV3-onnx/tree/d0a0270e60b96d5066cfe7ebed1f7c2872361c43 — пин текущего сайта из JS; сами большие графы заново не скачивались.
- https://github.com/maxmelichov/BlueTTS/tree/261a785c1080dacf0c264208b6c2bbfa5009278d и https://github.com/maxmelichov/MamboTTS/tree/30db70df89c540d646bd829695447003b2392ac5 — проверенные checkout, не подтверждение идентичности web native engine.

## Статический аудит совместимости прежнего локального vector_estimator с GPU packer

Файл `smoke-model/vector_estimator.onnx` (256 529 676 bytes, SHA-256 `674f90f97916ef6b8616fbdd5621aabdc2b7a607f55f9ffbf5a6071f429afd7c`) прочитан только через protobuf metadata и byte ranges. Все **351 ожидаемый initializer из 352** присутствуют: точные формы, FP32 dtype, raw_data длина = число элементов ×4, non-external. Единственный неиспользуемый initializer: `vf.main_blocks.3.attn.increments`. 351 требуемый initializer содержит 256 053 632 byte raw data; все 58 pointwise 1×1 весов в форме `[out,in,1]`, что явно поддерживается `load_weights` как альтернативный onnx_plain путь (`weight_mmT` не найден). Все 28 глубинных ConvNeXt node names и `[5]` kernel_shape совпали; dilation 1/2/4/8 в четырёх superblocks совпадают. Проверены также пути имени attention MatMul для разрешения веса.

Проверка формата Constant: `/vf/time_encoder/sinusoidal/Mul_1` использует `Constant` с FP32 `[1,32]`, 128 bytes raw_data, 0 inline values в сыром protobuf. **Это не несовместимость:** реальный `onnx.rs::parse_node` строки 228–241 уже переводит raw_data встроенного Constant в inline float32; `model::time_freqs()` получает 32 значения после такого преобразования. Поэтому статический формат ожидаемых весов соответствует packer, но без реального GPU self-check численную эквивалентность не считать доказанной.

`selfcheck/golden.bin` из MamboTTS и подготовленного native port совпадают по SHA-256 `0c1760083d882693ec29f629d1689f411c61fd34cfa827e860242f479f134bdc` (9216 bytes, 2304 float32). `golden.py` явно документирует генерацию этого эталона из v3.0.1 `d0a0270e`, `onnx/`, CPU ORT 1.23.2. Наш `onnx_plain` имеет другой SHA и прежний экспорт, поэтому этот эталон может обнаружить реальное численное расхождение — проверка должна оставаться обязательной, fallback на CPU при ошибке корректен. Модели и эталоны не перезаписывались, массивы больших весов не извлекались.

Для локального onnx_plain проведена также численная проверка двумя точными входами golden на ORT CPU 1.23.2: 2304 результата, общий maxAbsDiff 2,325·10⁻⁶ (допуск 1·10⁻³). Эти checkpoint/export совместимы с эталоном в заданном допуске на CPU. Физический Vulkan-адаптер по-прежнему должен пройти тот же тест сам.
