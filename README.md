<h1>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/images/earthworks-dark.svg">
    <img src="docs/images/earthworks-light.svg" alt="Earthworks" height="72">
  </picture>
</h1>

[![CI status](https://img.shields.io/github/actions/workflow/status/AssemblyEngineers/assembly-earthworks/verify.yml?branch=main&label=CI)](https://github.com/AssemblyEngineers/assembly-earthworks/actions/workflows/verify.yml?query=branch%3Amain)
[![Latest release](https://img.shields.io/github/v/release/AssemblyEngineers/assembly-earthworks?filter=!*api*&label=release&color=c93a28)](https://github.com/AssemblyEngineers/assembly-earthworks/releases)
[![Apache License 2.0](https://img.shields.io/github/license/AssemblyEngineers/assembly-earthworks?label=license&color=blue)](LICENSE)

Earthworks shapes the ground in Minecraft. You write "flat at Y 69 here, and leave that corner alone",
and it works out the slopes, the soil and the plants in between. It is an extension for
[Assembly Engine](https://github.com/AssemblyEngineers/assembly-engine), which shows you every block before it changes one.

[Website](https://assemblyengine.org/extensions/earthworks/) ·
[Guide](https://assemblyengine.org/docs/latest/guides/earthworks/) ·
[Reference](docs/reference.md) ·
[Releases](https://github.com/AssemblyEngineers/assembly-earthworks/releases)

| Before | Plan | After |
| :---: | :---: | :---: |
| <img src="docs/images/earth-before.svg" width="270" alt="A steep grass hillside"> | <img src="docs/images/earth-plan.svg" width="270" alt="The same hillside with the ground to change in orange"> | <img src="docs/images/earth-after.svg" width="270" alt="The hillside with a level strip cut into it and stepped banks on both sides"> |
| The ground as it is. | Each block that would change. | Banks that meet the hillside. |

## What it does

- Levels pads and terraces into a hillside, with banks as steep as you say.
- Raises hills, and digs ponds and channels.
- Puts matching soil and plants on the new ground.
- Leaves alone what you mark to keep.

## What it looks like

A level pad for a cabin, on a hillside:

```
earthwork hillside {
  areas = [
    { box = { min = [16, 58, 126] max = [58, 84, 158] } }
  ]
  pads = [
    { box = { min = [30, 58, 136] max = [42, 84, 148] } level = 69 }
  ]
  keep = [
    { box = { min = [48, 58, 126] max = [58, 84, 158] } }
  ]
  cut_slope = 1
  fill_slope = 1
}
```

Nothing outside `areas` changes, `pads` are the flat parts, and `keep` is ground to leave alone. A
slope of 1 rises one block for each block across.

## Start

[Shape ground with Earthworks](https://assemblyengine.org/docs/latest/guides/earthworks/) installs the extension and builds this pad. You
need [`ae`](https://assemblyengine.org/docs/latest/guides/first-plan/) and a world with natural ground. To draw the shapes instead of
writing them, use [Assembly Studio](https://github.com/AssemblyEngineers/assembly-studio).

## Status

Earthworks is under active development. Try it on a copy of your world first, and keep a backup.
Report a bug or suggest an idea in the [issues](https://github.com/AssemblyEngineers/assembly-earthworks/issues).

## Working on Earthworks

You need Java 25.

- [Reference](docs/reference.md): building, testing, the packages for other extensions, every
  design input and the saved formats
- [Contributor instructions](AGENTS.md): the rules of this repository

## License

[Apache License 2.0](LICENSE)
