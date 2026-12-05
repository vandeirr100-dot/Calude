# 📺 TV Mundo

App Android (celular, tablet e **Android TV / TV Box**) para assistir canais de TV ao vivo
do Brasil e do mundo, usando as listas públicas do projeto
[iptv-org](https://github.com/iptv-org/iptv) — canais abertos e gratuitos.

## Baixar o APK

Vá em **Releases** (lado direito da página do repositório) e baixe o `TVMundo.apk` mais recente.
Cada envio para o branch `tv-mundo` compila uma nova versão automaticamente (GitHub Actions).

## O que tem

- 🇧🇷 **Brasil**, **canais em português**, **países** (todos), **categorias** (notícias, esportes,
  filmes, infantil, música…) e **Mundo** (todos os ~10 mil canais)
- 🔎 Busca por nome, categoria ou país
- ⭐ Favoritos (segure em um canal)
- ➕ **Minhas listas**: adicione qualquer lista M3U pelo link
- ▶️ Player em tela cheia (HLS/DASH via Media3/ExoPlayer), troca de canal com ◀ ▶,
  CH+/CH− ou ▲ ▼ no controle remoto
- 📴 A última lista carregada fica salva e abre mesmo sem internet

> Alguns canais podem estar fora do ar ou bloqueados por região — isso depende de cada emissora.
> Canais pagos (TV por assinatura) não estão nas listas públicas.

## Compilar no PC

Abra a pasta no Android Studio e rode, ou no terminal: `./gradlew assembleRelease`
(o APK sai em `app/build/outputs/apk/release/`).

A chave `app/tvmundo.keystore` (senha `tvmundo123`) serve só para assinar este app,
para que as atualizações instalem por cima da versão anterior.
