#!/bin/sh

printf '\033[1m=== libghostty-cmp Terminal Showcase ===\033[0m\n\n'

printf '\033[1mTruecolor RGB gradient:\033[0m\n'
for i in 0 16 32 48 64 80 96 112 128 144 160 176 192 208 224 240 255; do
  printf '\033[48;2;%d;90;%dm  \033[0m' "$i" "$((255 - i))"
done
printf '\n\n'

printf '\033[1mText attributes:\033[0m\n'
printf '  \033[1mBold\033[0m  \033[2mDim\033[0m  \033[3mItalic\033[0m  \033[4mUnderline\033[0m  \033[4:3m\033[58;2;255;107;107mCurly\033[0m  \033[9mStrikethrough\033[0m  \033[7mInverse\033[0m\n\n'

printf '\033[1mOSC 8 hyperlink:\033[0m\n'
printf '  \033]8;;https://github.com/xchacha20-poly1305/libghostty-cmp\033\\libghostty-cmp on GitHub\033]8;;\033\\\n\n'

printf '\033[1mUnicode & Emoji:\033[0m\n'
printf '  👻 Ghostty · 中文测试 · 日本語 · 👨‍👩‍👧‍👦 👍🏽 🇨🇳 🇺🇳\n'
