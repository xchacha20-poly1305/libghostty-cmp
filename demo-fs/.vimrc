set nocompatible
filetype plugin indent on
syntax on

set encoding=utf-8
set fileencodings=utf-8,latin1

set number
set cursorline
set laststatus=2
set showcmd
set ruler

set tabstop=4
set shiftwidth=4
set expandtab
set autoindent
set smartindent

set hlsearch
set incsearch
set ignorecase
set smartcase

set mouse=a
if !has('nvim')
  set ttymouse=sgr
endif

set termguicolors
let &t_8f = "\<Esc>[38;2;%lu;%lu;%lum"
let &t_8b = "\<Esc>[48;2;%lu;%lu;%lum"

set noswapfile
set nobackup
set nowritebackup

silent! colorscheme habamax
