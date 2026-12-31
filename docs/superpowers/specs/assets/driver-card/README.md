# Background of the driver card

`/stats driver` writes its figures onto `src/main/resources/discord/driver-card-background.png`. To change the picture:

1. Copy this folder to an empty work folder. Add `ConthraxSb.ttf` and `ctc-logo-white.png` as `logo.png`, both from
   `src/main/resources/static/admin/`.
2. In the work folder run `npm pack three@0.170.0 && mkdir pkg && tar xzf three-0.170.0.tgz -C pkg`.
3. Draw the driver, then the card:

   ```bash
   shot() { chromium --headless --user-data-dir="$PWD/profile" --allow-file-access-from-files --hide-scrollbars \
     --use-angle=swiftshader --enable-unsafe-swiftshader --default-background-color=00000000 \
     --window-size=1080,1920 --virtual-time-budget=60000 --screenshot="$PWD/$2" "file://$PWD/$1"; }
   shot helmet.html fig.png
   shot background.html background.png
   ```

4. Copy `background.png` to the path above and to this folder. When a box moves, change the positions in `DriverCardPainter`.
