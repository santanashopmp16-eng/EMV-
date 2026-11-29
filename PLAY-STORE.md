# Publicar o app EMV na Google Play

O app já sai pronto para a Play Store:
- Android 16 (API 36), como a Play exige para apps novos e atualizações desde 31/08/2026.
- Cada envio ao GitHub gera o `EMV.apk` e também o `EMV.aab`, que é o arquivo enviado para a Play.
- Pacote: `br.com.emvlog.app`.

## 1. Antes de tudo
1. Deixe este repositório **privado**: GitHub › Settings › Danger Zone › Change visibility › Private.
2. Crie a conta de desenvolvedor em https://play.google.com/console. A taxa é única, de US$ 25, e é preciso verificar a identidade com documento. Pode ser em nome da empresa (CNPJ) ou em nome de pessoa física.

## 2. Criar o app no Play Console
- Nome do app: **EMV**
- Idioma padrão: Português (Brasil)
- Tipo: App, Gratuito
- Em **Configurar › Assinatura de apps**, deixe a **Assinatura de apps do Google Play** ligada. O Google guarda a chave oficial do app, e a chave deste projeto serve só para enviar as versões ("chave de upload").

## 3. Distribuir só para a equipe (sem aparecer para o público)
Use **Testes › Teste fechado** (ou **Teste interno**, para até 100 pessoas):
1. Crie uma lista com os e-mails Google da equipe.
2. Envie o `EMV.aab` da página Releases deste repositório.
3. Mande para a equipe o link de participação que o Play Console gera. A pessoa aceita e instala pela Play Store, sem aviso de "fonte desconhecida".

Contas pessoais criadas depois de nov/2023 precisam fazer um teste fechado com pelo menos 12 testadores por 14 dias antes de publicar em produção. Para usar só na equipe, o teste fechado já resolve.

## 4. Textos da página do app
- **Descrição curta:** Conferência, remanejamento e coletas da EMV, com leitor de código rápido.
- **Descrição completa:** App da EMV para a equipe de logística. Confira notas e volumes com o leitor de código de barras nativo, faça remanejamentos, registre faltas, acompanhe coletas e entregas. Quem usa o QR do local pode entrar com a digital ou o rosto do próprio celular. Motoristas podem compartilhar a localização só durante a entrega, com aviso na tela.
- **Categoria:** Empresa (Business)
- **Política de privacidade:** https://emvlog.rf.gd/privacidade.php
- **Contato:** o e-mail da empresa.

## 5. Formulários do Play Console (respostas)
**Acesso ao app:** "Todas ou algumas funcionalidades são restritas". Informe um login e uma senha de teste que só veja dados de exemplo. Crie um usuário só para isso no sistema; não use o de administrador.

**Anúncios:** não contém anúncios.

**Segurança dos dados:**
| Dado | Coletado | Compartilhado | Finalidade | Opcional |
|---|---|---|---|---|
| Localização precisa | Sim | Não | Funcionalidade do app (acompanhar a entrega) | Sim (só motoristas, só durante a entrega) |
| Nome | Sim | Não | Funcionalidade do app, gerenciamento da conta | Não |
| Número de telefone | Sim | Não | Funcionalidade do app (WhatsApp do entregador) | Sim |
| Outros IDs (RG do entregador) | Sim | Não | Funcionalidade do app (comprovante de coleta) | Sim |
| Fotos | Sim | Não | Funcionalidade do app (avarias) | Sim |

Responda também:
- Os dados são criptografados em trânsito (HTTPS).
- O usuário pode pedir a exclusão dos dados pelo encarregado (LGPD).
- A digital e o rosto do celular não são coletados: ficam no aparelho (Android Keystore).

**Permissões especiais:**
- **Serviço em primeiro plano, tipo localização (FOREGROUND_SERVICE_LOCATION):** declare como "Navegação / acompanhamento de entrega iniciado pelo usuário". O motorista abre o link da entrega e o app envia a posição até a entrega, com notificação fixa e botão "Parar". O Google pede um vídeo curto mostrando isso. Grave a tela do celular abrindo o link do motorista, a notificação aparecendo e o botão "Parar".
- **Localização em segundo plano:** o app **não** pede ACCESS_BACKGROUND_LOCATION, então não há formulário de localização em segundo plano.

**Classificação de conteúdo:** questionário "Utilitário / produtividade". Responda "não" a violência, apostas etc.

**Público-alvo:** maiores de 18 anos.

## 6. Chave particular (opcional, recomendado)
Com a Assinatura de apps do Google Play, a chave deste projeto é só a de upload. Se quiser trocar por uma chave particular:
1. Gere um keystore no computador:
   `keytool -genkeypair -v -keystore emv.jks -alias emv -keyalg RSA -keysize 4096 -validity 10000`
2. No GitHub › Settings › Secrets and variables › Actions, crie estes secrets:
   - `EMV_KEYSTORE_B64`: o arquivo em base64 (`base64 -w0 emv.jks`)
   - `EMV_KEYSTORE_SENHA`
   - `EMV_CHAVE_ALIAS` (= `emv`)
3. Os próximos APK/AAB já saem assinados com ela.

Nunca mande o keystore nem as senhas por chat.
