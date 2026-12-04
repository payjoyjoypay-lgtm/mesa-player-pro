# Mesa Player Pro — protótipo Android

Esta branch isola o trabalho Android sem alterar a versão web/PWA da branch `main`.

## Objetivo da primeira prova

Verificar, em um aparelho Android real, se o áudio reproduzido pelo player oficial do YouTube incorporado em uma WebView do Mesa Player Pro pode ser recebido pela API nativa `AudioPlaybackCapture`.

A prova deve mostrar um medidor de nível de áudio (RMS/pico) para confirmar se existe sinal capturado. Nesta fase, não aplicar efeitos nem substituir o áudio original.

## Regras e limitações

- Solicitar `RECORD_AUDIO` e consentimento explícito do usuário via `MediaProjectionManager`.
- A captura de reprodução exige Android 10 (API 29) ou superior.
- A captura depende do uso de áudio e da política de captura definidos pelo player de origem. O Android não permite contornar uma política que bloqueie a captura.
- Para áudio do YouTube incorporado na própria WebView, validar primeiro se o áudio do WebView é exposto à captura no aparelho. Não presumir que funciona.
- Não baixar, extrair ou armazenar faixas do YouTube. Usar o player incorporado oficial.
- Se a captura não funcionar, manter a reprodução original e registrar o resultado; não simular processamento.

## Etapas

1. Criar um app Android de teste separado, mantendo a interface atual em `main`.
2. Exibir o player incorporado oficial do YouTube.
3. Pedir autorização de captura e iniciar `AudioRecord` com `AudioPlaybackCaptureConfiguration`.
4. Mostrar um medidor simples para detectar sinal.
5. Testar em aparelho real e registrar modelo/versão Android e resultado.
6. Somente após sinal confirmado, avaliar a ponte PCM para o motor de efeitos da mesa.

## Critério de aprovação

O medidor deve responder claramente ao áudio do vídeo incorporado, sem depender do microfone. Se o medidor não detectar o áudio, a integração de efeitos para YouTube não deve avançar por esse caminho.

## Relação com o projeto atual

A versão web continua na branch `main`. Esta branch é experimental e não deve ser mesclada até a prova técnica passar e o fluxo ser validado.
