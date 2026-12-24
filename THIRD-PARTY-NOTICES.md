# Third-party notices

KaiTerm for JVM desktop includes the components below. Each stays under its own license. The license texts are in [`licenses`](https://github.com/kaiterm-dev/app-desktop/tree/master/licenses) and inside the packaged app.

## Libraries

| Component | License |
| --- | --- |
| Kotlin standard library, kotlinx.coroutines, kotlinx.serialization, kotlinx-datetime, atomicfu, JetBrains annotations | [Apache 2.0](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/Apache-2.0.txt) |
| Compose Multiplatform and AndroidX libraries | [Apache 2.0](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/Apache-2.0.txt) |
| Skiko | [Apache 2.0](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/Apache-2.0.txt) |
| Skia, built into Skiko, with its [own third-party components](https://skia.googlesource.com/skia/+/main/third_party/) | [BSD 3-Clause](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/Skia.txt) |
| JediTerm (dual LGPL 3.0 or Apache 2.0, used under Apache 2.0) | [Apache 2.0](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/Apache-2.0.txt) |
| [pty4j](https://github.com/JetBrains/pty4j) | [EPL 1.0](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/EPL-1.0.txt), with an [additional permission](https://github.com/kaiterm-dev/app-desktop/blob/master/LICENSE-EXCEPTION.md) in KaiTerm's license |
| WinPTY, included in pty4j | [MIT](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/WinPTY.txt) |
| Windows Terminal OpenConsole and ConPTY, included in pty4j | [MIT](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/Windows-Terminal.txt) |
| JNA (dual LGPL 2.1 or Apache 2.0, used under Apache 2.0) | [Apache 2.0](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/Apache-2.0.txt) |
| FlatLaf | [Apache 2.0](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/Apache-2.0.txt) |
| JetBrains Runtime API, jvm-native-trusted-roots, JSpecify | [Apache 2.0](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/Apache-2.0.txt) |
| [MariaDB Connector/J](https://github.com/mariadb-corporation/mariadb-connector-j) | [LGPL 2.1 or later](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/LGPL-2.1.txt) |
| Bouncy Castle | [MIT](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/BouncyCastle.md) |
| SLF4J | [MIT](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/SLF4J.txt) |
| libssh2 | [BSD 3-Clause](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/libssh2.txt) |
| OpenSSL 3 (libcrypto) | [Apache 2.0](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/Apache-2.0.txt) |

## Runtime

Packages include a reduced [JetBrains Runtime](https://github.com/JetBrains/JetBrainsRuntime), an OpenJDK build under the GNU General Public License version 2 with the Classpath Exception. Its license and notices are in the `legal` folder of the bundled runtime.

## Icons and themes

| Component | License |
| --- | --- |
| [Phosphor Icons](https://phosphoricons.com), in `res/phosphoricons` | [MIT](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/Phosphor-Icons.txt) |
| [Gogh](https://github.com/Gogh-Co/Gogh) terminal themes, in `res/themes.json` (dual MIT or Apache 2.0, used under MIT) | [MIT](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/Gogh.txt). Theme authors are named in the file. |

## Fonts

| Font | Copyright | License |
| --- | --- | --- |
| Anonymous Pro Regular (`AnonymousPro.ttf`) | Copyright (c) Mark Simonson 2009-2010. All rights reserved, with Reserved Font Name Anonymous Pro | [OFL 1.1](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/OFL-1.1.txt) |
| B612 Mono Regular (`B612.ttf`) | Copyright 2012 The B612 Project Authors (https://github.com/polarsys/b612) | [OFL 1.1](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/OFL-1.1.txt) |
| Courier Prime Regular (`CourierPrime.ttf`) | Copyright 2015 The Courier Prime Project Authors (https://github.com/quoteunquoteapps/CourierPrime). | [OFL 1.1](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/OFL-1.1.txt) |
| Cousine Regular (`Cousine.ttf`) | Copyright 2026 The Cousine Project Authors (https://github.com/googlefonts/cousine) | [OFL 1.1](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/OFL-1.1.txt) |
| Cutive Mono Regular (`Cutive.ttf`) | Copyright 2012 The Cutive Project Authors (https://github.com/googlefonts/cutivemono) | [OFL 1.1](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/OFL-1.1.txt) |
| DM Mono Regular (`DM.ttf`) | Copyright 2020 The DM Mono Project Authors (https://www.github.com/googlefonts/dm-mono) | [OFL 1.1](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/OFL-1.1.txt) |
| DejaVu Sans Mono (`DejaVuSans.ttf`) | Copyright (c) 2003 by Bitstream, Inc. All Rights Reserved. DejaVu changes are in public domain | [Bitstream Vera and DejaVu](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/DejaVu.txt) |
| Fira Mono Regular (`Fira.ttf`) | Digitized data copyright © 2012-2015, The Mozilla Foundation and Telefonica S.A. | [OFL 1.1](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/OFL-1.1.txt) |
| Fragment Mono Regular (`Fragment.ttf`) | Copyright 2022 The Fragment-Mono Project Authors (https://github.com/weiweihuanghuang/fragment-mono) | [OFL 1.1](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/OFL-1.1.txt) |
| Hack Regular (`Hack.ttf`) | Copyright (c) 2018 Source Foundry Authors / Copyright (c) 2003 by Bitstream, Inc. All Rights Reserved. | [MIT and Bitstream Vera](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/Hack.md) |
| IBM Plex Mono (`IBMPlex.ttf`) | Copyright 2017 IBM Corp. All rights reserved. | [OFL 1.1](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/OFL-1.1.txt) |
| Inconsolata Regular (`Inconsolata.ttf`) | Copyright 2006 The Inconsolata Project Authors (https://github.com/cyrealtype/Inconsolata) | [OFL 1.1](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/OFL-1.1.txt) |
| Intel One Mono (`IntelOne.ttf`) | Copyright 2023-2024 The Intel One Mono Project Authors (https://github.com/intel/intel-one-mono) | [OFL 1.1](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/OFL-1.1.txt) |
| JetBrains Mono Regular (`JetBrains.ttf`) | Copyright 2020 The JetBrains Mono Project Authors (https://github.com/JetBrains/JetBrainsMono) | [OFL 1.1](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/OFL-1.1.txt) |
| Lekton (`Lekton.ttf`) | Copyright (c) 2008, 2009, 2010, Accademia di Belle Arti di Urbino. Licensed under the SIL Open Font License, Version 1.1 | [OFL 1.1](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/OFL-1.1.txt) |
| Liberation Mono (`Liberation.ttf`) | Digitized data copyright (c) 2010 Google Corporation. Copyright (c) 2012 Red Hat, Inc. | [OFL 1.1](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/OFL-1.1.txt) |
| Libertinus Mono Regular (`Libertinus.ttf`) | Copyright 2025 The Libertinus Mono Project Authors (https://github.com/googlefonts/libertinus) | [OFL 1.1](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/OFL-1.1.txt) |
| Noto Sans Mono Regular (`NotoSans.ttf`) | Copyright 2022 The Noto Project Authors (https://github.com/notofonts/latin-greek-cyrillic) | [OFL 1.1](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/OFL-1.1.txt) |
| Oxygen Mono (`Oxygen.ttf`) | Copyright (c) 2012, Vernon Adams (vern@newtypography.co.uk), with Reserved Font Names 'Oxygen' | [OFL 1.1](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/OFL-1.1.txt) |
| PT Mono (`PT.ttf`) | Copyright © 2010 ParaType Inc., ParaType Ltd. All rights reserved, with Reserved Font Names "PT Sans", "PT Serif", "PT Mono" and "ParaType" | [OFL 1.1](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/OFL-1.1.txt) |
| Roboto Mono Regular (`Roboto.ttf`) | Copyright 2015 The Roboto Mono Project Authors (https://github.com/googlefonts/robotomono) | [OFL 1.1](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/OFL-1.1.txt) |
| Share Tech Mono (`ShareTech.ttf`) | Copyright (c) 2012, Carrois Type Design, Ralph du Carrois (post@carrois.com www.carrois.com), with Reserved Font Name 'Share' | [OFL 1.1](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/OFL-1.1.txt) |
| Source Code Pro (`SourceCodePro.ttf`) | © 2023 Adobe (http://www.adobe.com/), with Reserved Font Name ‘Source’ | [OFL 1.1](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/OFL-1.1.txt) |
| Space Mono Regular (`Space.ttf`) | Copyright 2016 The Space Mono Project Authors (https://github.com/googlefonts/spacemono) | [OFL 1.1](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/OFL-1.1.txt) |
| Syne Mono Regular (`Syne.ttf`) | Copyright 2019 The Syne Project Authors (https://gitlab.com/bonjour-monde/fonderie/syne-typeface) | [OFL 1.1](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/OFL-1.1.txt) |
| Ubuntu Mono (`Ubuntu.ttf`) | Copyright 2011 Canonical Ltd. Licensed under the Ubuntu Font Licence 1.0 | [UFL 1.0](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/UFL-1.0.txt) |
| VT323 Regular (`VT323.ttf`) | Copyright 2011, The VT323 Project Authors (peter.hull@oikoi.com) | [OFL 1.1](https://github.com/kaiterm-dev/app-desktop/blob/master/licenses/OFL-1.1.txt) |
