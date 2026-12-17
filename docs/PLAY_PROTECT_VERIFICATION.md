# Verificação Oficial & Remoção de Avisos do Google Play Protect

> **Importante:** Este guia reúne **apenas meios legítimos e oficiais do Google** para que o **TenshiEditor** (`com.tenshieditor.app`) seja instalado sem avisos de risco ou bloqueios do Play Protect em dispositivos Android certificados.

---

## 1. O que já foi corrigido no código do TenshiEditor (`v0.3.0`)

1. **Remoção da permissão `REQUEST_INSTALL_PACKAGES`:**
   - Um APK instalado fora da Play Store que declara permissão para baixar e instalar outros APKs é um dos principais gatilhos heurísticos do Google Play Protect.
   - A checagem de atualização continua validando via HTTPS + Rust se há nova versão no GitHub Releases, mas abre a página oficial da Release no navegador com segurança, sem permissão de auto-instalação.
2. **Assinatura moderna obrigatória (APK Signature Scheme v2 + v3 + v4):**
   - `signingConfigs.release` assina com v2, v3 e v4 usando sempre a mesma chave fixa (`tenshi-release.jks`), construindo reputação contínua para o par *(applicationId + certificado)*.
3. **Permissões mínimas, zero `FileProvider` ocioso & `targetSdk = 35` / `compileSdk = 36`:**
   - Zero SDKs de anúncios, zero trackers, zero carregamento dinâmico de código, zero `FileProvider` ou código de auto-instalação de APK, `android:usesCleartextTraffic="false"` e `android:allowBackup="false"`.

---

## 2. Por que o aviso ainda pode aparecer no Brasil (Política Android 2026)

Desde **30 de setembro de 2026**, o Google ativou no **Brasil** a verificação obrigatória de identidade de desenvolvedores (**Android Developer Verification**) em aparelhos Android certificados (incluindo Samsung Galaxy A34 5G). Mesmo um app 100% limpo exibe alerta se o `applicationId` + certificado não estiver registrado em uma conta verificada do Google.

---

## 3. Passos Oficiais para Eliminar o Aviso Definitivamente

### Opção A — Google Play Console (Faixa de Teste Interno — Melhor Experiência)
1. Crie uma conta no [Google Play Console](https://play.google.com/console) (taxa única de US$ 25, verificação de identidade).
2. Crie o app `com.tenshieditor.app` com **Play App Signing** ativado.
3. Publique o APK/AAB na faixa **Teste Interno** (*Internal Testing*) — leva poucos minutos, **não exige revisão pública nem 12 testadores**, e qualquer aparelho listado instala direto pela Play Store com **zero avisos do Play Protect**.

### Opção B — Android Developer Console (Distribuição Direta / GitHub Releases)
Se preferir continuar distribuindo o APK diretamente pelo GitHub Releases sem listar na Play Store:
1. Acesse o **Android Developer Console** oficial do Google para desenvolvedores fora da Play Store (há modalidade de **distribuição limitada** gratuita/reduzida para criadores independentes e até ~50 dispositivos, além da conta padrão).
2. Registre o pacote `com.tenshieditor.app` e vincule a impressão digital **SHA-256 pública** do seu keystore `tenshi-release.jks`.
3. Para visualizar apenas a impressão digital pública (sem expor nenhuma senha no terminal):
   ```powershell
   keytool -list -keystore <caminho-do-seu-keystore>\tenshi-release.jks -alias tenshi
   ```
   Copie o campo `SHA256: XX:XX:...` e cole no console do Google.

### Opção C — Apelação Oficial de Falso-Positivo do Play Protect
Se o Play Protect exibir bloqueio específico em alguma release do GitHub:
1. Abra o formulário oficial: [Google Play Protect Appeals](https://support.google.com/googleplay/android-developer/contact/protectappeals).
2. Informe o link direto do APK assinado na Release do GitHub (ex.: `https://github.com/ayatotenshipj-boop/TenshiEditor/releases/download/v0.3.0/TenshiEditor-v0.3.0-arm64-v8a.apk`).
3. Descreva brevemente: *"Aplicativo open-source de edição de vídeo offline (Jetpack Compose + Media3 + Rust), sem anúncios, sem coleta de dados, sem `REQUEST_INSTALL_PACKAGES`, em total conformidade com a política de Mobile Unwanted Software."*

### Dica para testes locais durante o desenvolvimento
Instalações via **ADB** (`adb install -r TenshiEditor.apk`) são o canal oficial de desenvolvimento do Android e não passam pelo fluxo de bloqueio de sideload via navegador.
