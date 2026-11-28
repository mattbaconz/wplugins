# Third-party notices

WDoctor is licensed under the Apache License 2.0 (see `LICENSE`). Its jars bundle the libraries below. In the plugin jar (`WDoctor-<version>.jar`) ASM, SnakeYAML and Gson are relocated under `dev.pluglabs.w.doctor.libs`. The CLI jar (`WDoctor-CLI-<version>.jar`) bundles them unrelocated, plus picocli.

| Library | Version | Licence | Copyright | Source |
|---|---|---|---|---|
| ASM, ASM Commons | 9.11.1 | BSD 3-Clause (below) | 2000-2011 INRIA, France Telecom | https://asm.ow2.io/ |
| SnakeYAML | 2.7 | Apache License 2.0 | 2008 SnakeYAML | https://bitbucket.org/snakeyaml/snakeyaml |
| Gson | 2.15.0 | Apache License 2.0 | 2008 Google Inc. | https://github.com/google/gson |
| picocli (CLI jar only) | 4.7.7 | Apache License 2.0 | 2017 Remko Popma | https://picocli.info/ |

The full Apache License 2.0 text is in `LICENSE`. None of the Apache-licensed libraries above ships a NOTICE file in its published jar.

## ASM licence

```text
ASM: a very small and fast Java bytecode manipulation framework
Copyright (c) 2000-2011 INRIA, France Telecom
All rights reserved.

Redistribution and use in source and binary forms, with or without
modification, are permitted provided that the following conditions
are met:
1. Redistributions of source code must retain the above copyright
   notice, this list of conditions and the following disclaimer.
2. Redistributions in binary form must reproduce the above copyright
   notice, this list of conditions and the following disclaimer in the
   documentation and/or other materials provided with the distribution.
3. Neither the name of the copyright holders nor the names of its
   contributors may be used to endorse or promote products derived from
   this software without specific prior written permission.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE
LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF
THE POSSIBILITY OF SUCH DAMAGE.
```
