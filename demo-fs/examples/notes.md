# Terminal Notes · 终端笔记

Open this file in **Vim** (`vim examples/notes.md`) to try syntax highlighting,
truecolor themes, line numbers, and mouse scrolling.

## Quick Vim Keys · 常用快捷键

| Key | Action | 说明 |
| --- | --- | --- |
| `i` | Insert mode | 进入插入模式 |
| `Esc` | Normal mode | 返回普通模式 |
| `/text` | Search | 搜索文本 |
| `:colorscheme desert` | Switch theme | 切换配色方案 |
| `:w` | Save | 保存文件 |
| `:q` / `:q!` | Quit | 退出 / 强制退出 |

## Sample Shell Pipeline

```sh
grep -n "libghostty" README.md | head -n 5
```
