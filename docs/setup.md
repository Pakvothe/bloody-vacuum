# Set it up

You need:

- a **Xiaomi Robot Vacuum H50 Pro** (`xiaomi.vacuum.ov42gl`) that already works in Xiaomi Home;
- a **Linux computer that is always on**, in the same network as the robot, with a processor from about 2013 or later (x86-64-v3) and glibc 2.34 or newer (Ubuntu 22.04, Debian 12, Fedora 35 or later);
- an **Android 10 or newer** phone.

In the router, give the computer and the robot a **fixed address**: if they change, the app or the relay stops finding them. The examples use `192.168.1.10` for the computer: write yours.

## 1. Get the files

Install `python3`, `git`, `socat`, `openssl`, `curl`, `qrencode` and `setpriv` (part of `util-linux`). On Debian or Ubuntu:

```sh
sudo apt install python3 git socat openssl curl qrencode util-linux
```

Then:

```sh
mkdir -p ~/server/bloody-vacuum && cd ~/server/bloody-vacuum
git clone https://github.com/Pakvothe/bloody-vacuum source
curl -fL -o relay https://github.com/Pakvothe/bloody-vacuum/releases/download/v0.1.0/bloody-vacuum-relay-0.1.0-linux-x86_64
chmod +x relay
```

Would you rather build it? See [the relay](../relay/README.md#build).

## 2. Sign in to Xiaomi

```sh
python3 source/tools/probe.py login --private private
```

It shows a QR code. Scan it with Xiaomi Home (*Profile*, the scan icon at the top) and confirm. Your password is not asked for.

> The `private` folder now holds a session that gives access to **your whole Xiaomi account**. Don't copy it to other places, don't send it and don't put it in a repository.

Find the robot and check that it answers:

```sh
python3 source/tools/probe.py find --private private
python3 source/tools/probe.py read --private private
```

These two only read. If `read` gets no answer, the computer and the robot are not in the same network (a guest or "devices" Wi-Fi is another network).

## 3. Choose what it may do

Until you say otherwise, the relay allows only "find the robot". Write the rest in `private/enabled.json`:

```sh
cat > private/enabled.json <<'JSON'
["start", "pause", "resume", "stop", "dock", "clean_rooms", "set", "run_plan",
 "empty_dust", "wash_mop", "dry_mop", "stop_station",
 "schedule_on", "schedule_save", "schedule_delete", "plan_save", "plan_delete"]
JSON
```

Leave out what you don't want: its button will not work in any phone. The last four change what is saved in the robot.

## 4. Leave it running

Write your computer's address in the service, then start it:

```sh
mkdir -p ~/.config/systemd/user
sed 's/192.168.1.10/YOUR.ADDRESS/' source/contrib/bloody-vacuum.service > ~/.config/systemd/user/bloody-vacuum.service
systemctl --user daemon-reload
systemctl --user enable --now bloody-vacuum
loginctl enable-linger            # so that it starts with the computer, before you log in
```

Check it. It must answer `{"ok":true}`:

```sh
curl -k https://192.168.1.10:8788/v1/health
```

**Firewall:** allow port 8788 only from your home network, and nothing from the internet. With `ufw`:

```sh
sudo ufw allow from 192.168.1.0/24 to any port 8788 proto tcp
```

## 5. Pair each phone

1. Install the app from the [releases](https://github.com/Pakvothe/bloody-vacuum/releases). `arm64` is for most phones; `armv7` is for old or very basic ones.
2. On the computer:

   ```sh
   cd ~/server/bloody-vacuum && ./relay pair --host 192.168.1.10
   ```

3. In the app, scan the code. It works once: run `pair` again for the next phone.
4. Accept the notifications if you want the notices.

`./relay phones` lists the paired phones and `./relay forget NAME` removes one.

## If something fails

| What you see | What to do |
|---|---|
| The app can't reach the server | Is the phone in the home Wi-Fi? Does step 4's `curl` answer? Is the port open in the firewall? |
| "Offline" | The relay is fine but the robot does not answer: is it on, and in the same network? |
| Orders fail and the state is right | The Xiaomi session ended. Repeat `login` and `find` (step 2), then `systemctl --user restart bloody-vacuum` |
| It worked and now nothing does | The computer's or the robot's address changed. Fix them in the router; `find` learns the robot's again |
| Notices arrive late or never | Android delays apps you hardly open. In the phone's settings, let Bloody Vacuum use the battery without limits |

The log: `journalctl --user -u bloody-vacuum`.

## Update

Download the new `relay` as in step 1 under another name, move it over the old one and restart the service. Phones stay paired. In the phone, install the new version over the old one.

## Remove it

```sh
systemctl --user disable --now bloody-vacuum
rm ~/.config/systemd/user/bloody-vacuum.service
```

Then delete `~/server/bloody-vacuum`. To end the session as well, change your Xiaomi password.

## Try it without a robot

An invented robot, house and map. No account, and nothing leaves your computer:

```sh
cd ~/server/bloody-vacuum
./relay demo                                        # leave it open
./relay pair --demo --host 192.168.1.10             # in another terminal
```

Pair the phone with that code. When you are done, use *Settings → Unpair this phone*.
