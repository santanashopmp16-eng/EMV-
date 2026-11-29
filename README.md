# App EMV (Android) — leitor nativo CameraX + Google ML Kit

O app abre o sistema da EMV (https://emvlog.rf.gd) num WebView e entrega à página um **leitor de código de barras nativo**:
câmera controlada pelo Android (CameraX) e reconhecimento pelo **Google ML Kit, no próprio aparelho, sem internet**.
Todas as telas e funções do sistema continuam as mesmas (é o mesmo site); só a câmera da bipagem fica nativa.

## Arquitetura

```
┌──────────────── tela ────────────────┐
│ WebView (página da EMV)               │  ← mira, picking, cartão de quantidade, registro (leitor.js / app.js)
│   fica transparente onde está a câmera│
├───────────────────────────────────────┤
│ PreviewView (CameraX)                 │  ← câmera nativa, atrás da página
└───────────────────────────────────────┘
        ▲ eventos {leu, estado, stats}        │ comandos {iniciar, mira, pausar, parar, lanterna, zoom, focar}
        └──── ponte segura WebMessageListener ┘  (só a origem https://emvlog.rf.gd, só a página principal)
```

* **Motor separado do estoque**: o motor (ScannerEngine) só reconhece e confirma o código; a gravação acontece na página,
  depois, de forma assíncrona (a conferência já grava primeiro no aparelho e sincroniza em segundo plano).
* **Fora do app** (navegador), o leitor web de sempre continua funcionando.

## O que o motor faz (requisitos)

| Requisito | Como |
|---|---|
| EAN-13/EAN-8 prioritários + UPC-A, UPC-E, Code 128 (e Code 39, ITF, QR quando a tela pede) | `BarcodeScannerOptions` só com os formatos da tela (menos formatos = mais rápido) |
| CameraX, foco automático contínuo | `LifecycleCameraController` (AF contínuo) + foco no centro da mira após 3,5 s sem leitura + toque para focar |
| Autozoom inteligente | `ZoomSuggestionOptions` do ML Kit, limitado ao zoom físico (no máx. 4×) |
| KEEP_ONLY_LATEST, nunca acumular fila | `STRATEGY_KEEP_ONLY_LATEST`; o quadro só é liberado quando o ML Kit termina — os que chegam antes são descartados |
| Resolução adaptativa | 1920×1080 em aparelho forte, 1280×720 nos demais; cai para 1280×720 sozinha se passar de 110 ms por quadro |
| Processamento local | ML Kit com o modelo embutido no APK (`barcode-scanning`), nada é enviado para servidor |
| Bip e vibração imediatos | no próprio motor, antes de avisar a página |
| Deduplicação inteligente / recontagem | `FiltroLeitura`: não conta de novo enquanto o código está na mira; conta de novo depois que sai por 450–800 ms |
| Validação do EAN | dígito verificador (EAN-8/13, UPC-A, ITF-14) + tamanho do formato; Code 128 com cara de EAN também é conferido |
| Zero leitura errada | o código precisa aparecer igual em 2 quadros (≈ 30–60 ms); QR vale no 1º (tem correção de erro) |
| Só o código mirado | descarta códigos fora da mira; com vários, vale o mais perto da linha central |
| Ciclo de vida | câmera presa ao ciclo de vida da Activity; ao fechar o leitor fica aquecida 15 s e depois é liberada (bateria/temperatura) |
| Medição | latência câmera→código (média e p95), quadros/s, lidos, descartados — toque em “⚡ Leitor nativo” na tela da câmera |

## Compilar

**Pelo GitHub (sem instalar nada):** cada envio para `main` roda `.github/workflows/apk.yml`: testes → APK → publica em
*Releases*. Link fixo para o celular: `https://github.com/<dono>/<repo>/releases/latest/download/EMV.apk`.

**No computador:** Android Studio (Koala ou mais novo) → *Open* nesta pasta → *Build › Build APK(s)*.
Ou, com JDK 17 + Android SDK 34 + Gradle 8.9: `gradle testReleaseUnitTest assembleRelease`
(APK em `app/build/outputs/apk/release/app-release.apk`).

Assinatura: `app/emv-validacao.keystore` é uma chave **de validação** (testes internos; mantém a mesma assinatura entre
versões). Para a Play Store, gere uma chave privada e guarde-a fora do repositório.

## Testes

* `app/src/test/…/FiltroLeituraTest.kt` (rodam no GitHub a cada envio): dígito verificador, tamanhos, confirmação em
  2 quadros, janela expirada, código parado na mira não repete, recontagem ao tirar e mostrar de novo, produtos
  consecutivos, estatísticas (média/p95/fps).
* **Testes reais obrigatórios no aparelho** (não dá para simular): códigos em movimento, distâncias, pouca luz, reflexo,
  danificados, pequenos, repetidos e consecutivos, aparelhos fracos e fortes, sessão longa (bateria/temperatura).
  Use o “⚡ Leitor nativo” para anotar latência, quadros/s e descartes em cada aparelho.
