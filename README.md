# Ghost Keyboard

Transforma o celular Android (9+) em um teclado Bluetooth HID para o PC.

## Compilar
1. Suba o projeto para um repositório no GitHub (branch `main`).
2. Aba **Actions** > workflow **Build APK** (roda sozinho a cada push).
3. Baixe o APK em **Artifacts** > `GhostKeyboard-debug`.

## Usar no Windows
1. Abra o app e aceite a permissão de Bluetooth.
2. Toque em **Visível**.
3. No Windows: Configurações > Bluetooth e dispositivos > Adicionar dispositivo > Bluetooth > "Ghost Keyboard".
4. Confirme o pareamento. O status no app muda para "Conectado".
5. Escolha o layout do seu Windows no botão **ABNT2 / US**.

Layout: o Windows interpreta códigos de tecla. Se o Windows está em Português (Brasil ABNT2), use ABNT2 no app.

## Xiaomi (MIUI / HyperOS)
- Configurações > Apps > Ghost Keyboard > Economia de bateria: **Sem restrições**.
- Ative "Inicialização automática" para o app.
- Mantenha o app aberto na tela (ele mantém a tela ligada).
- Se aparecer "Falha ao registrar HID", a ROM pode ter o perfil HID Device desativado. Atualizar o sistema ou testar outra ROM pode resolver.
- Se o pareamento travar: remova "Ghost Keyboard" do Windows, esqueça o PC no Bluetooth do celular e pareie de novo.

## Limitações
- Ctrl+Alt+Del não pode ser enviado (o Windows bloqueia).
- Tecla Win: toque = liga/desliga; segurar = envia Win sozinho (abre o menu Iniciar).
