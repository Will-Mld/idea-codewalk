# Codewalk plugin: Third-party notices

The Codewalk plugin ZIP contains the developer's own work (the plugin, the Codewalk walk player (Python and an HTML
page), the walk-writing prompts and one example walk) and one third-party program, PlantUML, described below.

## PlantUML 1.2026.9, MIT edition (folder `plantuml/`)

"＋ New walk" uses PlantUML to draw a new walk's diagrams. The plugin ships the PlantUML project's own release file,
`plantuml-mit-1.2026.9.jar`, unchanged (SHA-256 835b2f2eb1d756da3f03bffdbd0baf252b4b858547a741ac8e972958a09c7f91),
and runs it as a separate program with the IDE's own Java; the plugin does not load or link it.

PlantUML is not covered by the Codewalk license (LICENSE.md). It is provided under its own licenses, which the Codewalk
license does not limit:

- PlantUML, (C) Copyright 2009-2027, Arnaud Roques: the MIT License.
- ditaa (packages `org.stathissideris.*`), Copyright (C) 2004-2011 Efstathios Sideris: the GNU Lesser General Public
  License, version 3 or (at your option) any later version.
- Smetana (packages `gen.*`, `h.*`, `smetana.*`), PlantUML's Java translation of Graphviz/Dot, Copyright (c) 2011 AT&T
  Intellectual Property and (C) 2009-2022 Arnaud Roques: the Eclipse Public License 1.0.
- The icons, sprites, themes and libraries PlantUML includes, as their authors state them in PlantUML's license text.
- A minimal Graphviz for Windows packed inside the jar (`net/sourceforge/plantuml/windowsdot/graphviz.dat`): Graphviz
  2.44.1, (c) AT&T Intellectual Property and the Graphviz contributors, under the Eclipse Public License 1.0; with
  expat 2.1.0 (MIT License) and Microsoft's Visual C++ runtime (`vcruntime140.dll`), which the PlantUML project
  redistributes under Microsoft's terms for that runtime. According to the PlantUML project, PlantUML unpacks these
  into a temporary folder and runs them only on Windows when no Graphviz is installed.

The full notices and license texts are in the plugin's `plantuml/` folder: NOTICE.txt (PlantUML's license as the jar
prints it, and the ditaa, Smetana and expat notices), LGPL-3.0.txt, GPL-3.0.txt and EPL-1.0.txt.

PlantUML is provided as is, without warranty of any kind and without liability, on behalf of all of its authors and
contributors. Any terms that differ from its licenses are offered by the Codewalk developer alone, not by PlantUML's,
ditaa's or Graphviz's authors.

The complete source code of this PlantUML edition, including the ditaa and Smetana parts, is published by the PlantUML
project at https://repo1.maven.org/maven2/net/sourceforge/plantuml/plantuml-mit/1.2026.9/plantuml-mit-1.2026.9-sources.jar
and https://github.com/plantuml/plantuml/tree/v1.2026.9; a copy of that sources jar is attached to each release at
https://github.com/Will-Mld/idea-codewalk/releases. The bundled Graphviz is built from Graphviz 2.44.1
(https://gitlab.com/graphviz/graphviz/-/tags/2.44.1; the PlantUML project's Windows build is in
https://github.com/plantuml/graphviz-distributions), expat from https://github.com/libexpat/libexpat/tree/R_2_1_0.
You may replace the jar with your own build of PlantUML.

Diagrams that PlantUML draws from your sources are yours; PlantUML's license does not cover them.

## Used at run time, not bundled

The plugin uses parts of the JetBrains IDE (the IntelliJ Platform, its embedded browser JCEF, and Gson), which ship
with the IDE under their own licenses. Programs it can work with are not bundled and are installed by you: Python, the
Codex CLI and Claude Code. Services are used with your own accounts: Microsoft Azure Speech, OpenAI, Anthropic.

JetBrains, IntelliJ, Microsoft, Azure, OpenAI, Codex, Anthropic, Claude, Python, PlantUML and Graphviz are names or
trademarks of their owners. They are used only to say what the plugin works with or contains; the plugin is not
affiliated with or endorsed by them.
