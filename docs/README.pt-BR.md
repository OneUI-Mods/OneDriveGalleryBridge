# OneDrive Gallery Bridge

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · **Português (Brasil)** · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · [Español](README.es.md)

OneDrive Gallery Bridge é um módulo Vector que permite transmitir fotos e vídeos do OneDrive diretamente na Galeria Samsung. As pastas dentro de `Galaxy Gallery` ou `Samsung Gallery` no OneDrive aparecem como álbuns individuais e são mescladas quando há um álbum local com o mesmo nome.

## Configuração

Compatível apenas com dispositivos `arm64-v8a` rodando Android 17 (API 37) ou superior. Requer Galeria Samsung, Vector com libxposed API 102 e uma conta pessoal da Microsoft. Testado no Galaxy S26 Ultra com One UI 9.

1. Instale o APK assinado pelo [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) ou em [GitHub Releases](https://github.com/OneUI-Mods/OneDriveGalleryBridge/releases/latest).
2. Ative o OneDrive Gallery Bridge no Vector, selecione a Galeria Samsung (`com.sec.android.gallery3d`) no escopo e reinicie a Galeria.
3. [Registre um aplicativo no Microsoft Entra](https://learn.microsoft.com/en-us/graph/auth-register-app-v2) com suporte a contas pessoais da Microsoft. Em **Autenticação**, adicione `dev.ryuya.galleryonedrive://oauth2redirect` em **Aplicativos móveis e de área de trabalho** e inclua a permissão delegada `Files.Read` do Microsoft Graph.
4. Toque no ícone de engrenagem no Bridge para abrir **Configurações do OneDrive**, informe o ID do aplicativo (cliente) e entre com sua conta Microsoft. Não é necessário criar segredo de cliente.

### Atualizando da v0.3.0

Instale o novo pacote `net.ryuya_dev.galleryonedrive` e ative-o para a Galeria Samsung no Vector, reutilizando o ID do aplicativo e o URI de redirecionamento existentes. Desative ou desinstale o app antigo antes de entrar para evitar conflito no redirecionamento.

## Álbuns e sincronização

- O Bridge procura `Galaxy Gallery` ou `Samsung Gallery` na raiz do OneDrive e nas pastas `画像` e `Pictures`, carregando as subpastas da primeira correspondência como álbuns.
- A sincronização lê apenas o índice; miniaturas e originais são carregados sob demanda. Edição e exclusão de mídia do OneDrive pela Galeria Samsung não são suportadas.
- Em **Menu → Configurações → Sincronizar com o OneDrive** na Galeria Samsung, é possível escolher álbuns, ativar atualização automática e definir preferências de Wi-Fi e roaming. A tela mostra pastas e itens processados junto aos totais descobertos.
- A sincronização periódica em segundo plano respeita a restrição de bateria não baixa para economizar energia.
- Conecta-se diretamente ao Microsoft Graph, sem depender do antigo serviço de sincronização OneDrive da Galeria Samsung.

## Aparência e licenças

- Usa Material 3 Dynamic Color em todo o app; a chave **Material You** vem ativada por padrão para acompanhar o papel de parede, usando o tema azul padrão quando desativada ou sem suporte.
- **Licenças de código aberto** lista e pesquisa em tela cheia o app e suas bibliotecas, permitindo ler e copiar o texto completo das licenças incluídas (a entrada do próprio app informa que nenhum arquivo de licença do app está embutido).

## Idiomas suportados

Tanto a interface do aplicativo quanto os textos injetados na Galeria Samsung oferecem suporte a 10 idiomas:

- 日本語 / English / 한국어 / 简体中文 / 繁體中文 / Русский / Português (Brasil) / Bahasa Indonesia / Türkçe / Español

O aplicativo Bridge oferece suporte às configurações de idioma por aplicativo do Android 13+ (**Configurações → Aplicativos → OneDrive Gallery Bridge → Idioma**). Além disso, o item de sincronização adicionado às configurações da Galeria Samsung (“Sincronizar com o OneDrive” etc.) e a mensagem de erro ao abrir as configurações são localizados automaticamente nos 10 idiomas conforme o idioma do dispositivo.

## Compatibilidade e atualizações

O Bridge aplica hooks somente ao processo principal da Galeria Samsung, ignorando processos auxiliares.

`GalleryDexResolvers` usa DexKit para localizar dinamicamente classes e métodos por recurso, enquanto `xposed-runtime-kit` fornece proteção contra travamentos e desotimização. `DexFeatureCache` mantém um cache persistente por versão da Galeria e valida versão do Bridge, build do SO e metadados do APK da Galeria antes de reutilizar.

Quando uma atualização invalida o cache, os recursos afetados são reanalisados em segundo plano; recursos compatíveis continuam funcionando e apenas os não verificados são ignorados.

### Proteção contra travamentos

`GalleryCrashGuard` inspeciona `ApplicationExitInfo` para evitar falsos bloqueios por encerramentos normais ou liberação de memória e pausa automaticamente os hooks caso detecte travamentos repetidos na inicialização da Galeria Samsung. Verifique o status ou redefina manualmente em **Configurações do OneDrive → Proteção contra travamentos → Redefinir estado de proteção**; os hooks retomam ao reabrir a Galeria após redefinição ou atualização do Bridge, da Galeria ou do SO.

## Compilação

Use Android SDK 37.2, Build Tools 37.0.0 e JDK 17+ (`compileSdk 37.2`, `minSdk` e `targetSdk` em 37).

O APK suporta apenas `arm64-v8a` e inclui recursos somente para os 10 idiomas suportados. Compilações de lançamento usam R8 para reduzir código, recursos e uso de memória DEX no Vector.

```sh
./gradlew :app:assembleRelease :app:testDebugUnitTest :app:lintRelease
```

No Windows, use `gradlew.bat`. Assine o APK de lançamento compilado localmente antes de instalar.

## Links

[OneUI Mods](https://github.com/OneUI-Mods) · [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) · [GitHub Releases](https://github.com/OneUI-Mods/OneDriveGalleryBridge/releases/latest) · [Issues](https://github.com/OneUI-Mods/OneDriveGalleryBridge/issues)

## Apoie o desenvolvimento

Se este projeto é útil para você, considere apoiar meu trabalho pelo [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Apoie o desenvolvimento](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
