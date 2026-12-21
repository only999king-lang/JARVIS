# Jarvis (Milestone 4: offline model manager)

Native Android app: arc-reactor UI, voice in/out, Groq + Gemini (auto fallback), memory, phone commands, background service.

## APK banane ka tarika (sirf phone se, free)

1. github.com pe free account banao (ya login karo).
2. Naya repository banao, naam `jarvis`, **Public** ya Private (dono chalega).
3. Phone ke browser mein repo page par **Add file → Upload files** dabao.
4. Is zip ko phone mein extract karo (ZArchiver / Files app). **Andar ke saare files aur folders upload karo**, khaas kar `.github` folder. Agar `.github` hidden dikhe to Files app mein "Show hidden files" ON karo.
5. **Commit changes** dabao.
6. Repo mein **Actions** tab kholo. "Build Jarvis APK" chalna shuru ho jayega (3 se 6 minute). Na chale to us workflow par **Run workflow** dabao.
7. Green tick aane par us run ko kholo, neeche **Artifacts → Jarvis-debug-apk** download karo (zip hoga), extract karke `app-debug.apk` install karo ("Install unknown apps" allow karna padega).

Agar build fail ho to run ka error text copy karke mujhe bhej do, mai fix kar dunga.

## Pehli baar chalane par

1. App kholo, **Settings** tab mein Groq key (console.groq.com) aur/ya Gemini key (aistudio.google.com) paste karo, **Save**, phir **Keys test karo**.
2. **Doctor** tab: "Saari permissions do" dabao, phir "Battery Unrestricted" karo.
3. Vivo ke liye Doctor tab ke neeche wale 4 steps karo (Autostart, Background power, lock).
4. Mic dabao aur bolo, ya type karo.

## Kya kya kaam karta hai

- Chat: Groq (Llama 3.3 70B) pehle, fail ho to Gemini. Hinglish persona. Memory phone mein.
- Voice: Google speech recognition (internet chahiye) + phone ki Hindi/English TTS.
- Live mode (header mein LIVE): jawab ke baad Jarvis khud dobara sunta hai.
- Notification mein Talk / Stop button (app band hone par bhi).
- Phone commands (bina internet ke): torch, battery, time/date, volume, alarm, timer, call (naam ya number), app kholna, google/youtube search, wifi/bluetooth settings, notes, "yaad rakho".

Example: "torch on karo", "subah 6 baje alarm lagao", "5 minute ka timer", "mummy ko call karo", "whatsapp kholo", "note karo kal doodh lana", "yaad rakho meri behen ka naam Riya hai".

## Milestone 2 mein naya

- Weather (free, key nahi chahiye): "mausam kaisa hai", "kal Mumbai ka mausam". Settings mein apna shehar daalo.
- Khabrein: "aaj ki khabrein" (Google News RSS).
- SMS: "mummy ko sms bhejo ki main late aaunga". Jarvis pehle poochta hai, "haan" bologe tabhi bhejega.
- Reminder: "10 minute baad chai nikalna yaad dilana".
- Calculator: "12 x 4", "what is 15 plus 27".
- Notifications padhna: "meri notifications". Doctor tab se Notification access do (Android settings mein Jarvis ko allow karna padta hai).
- Models tab: tumhare phone ki RAM/storage ke hisaab se har offline model par RECOMMENDED / OK / SLOW / NOT RECOMMENDED. Download abhi band hai (engine agle milestone mein).
- Doctor tab mein SMS aur Notification access ke checks.

## Milestone 3a mein naya: screen dekhna

- "screen dekho" ya "screen par kya likha hai" bolo. Pehli baar Android ka "Start now" wala box aayega, allow karo.
- Jarvis khud background mein chala jata hai, 3 second baad jo app khuli hai uski screen dekhta hai (Gemini vision), aur jawab bolkar + notification mein batata hai.
- Notification mein "Dekho" button bhi hai: kisi bhi app mein ho, dabao aur Jarvis us screen ko samjhayega.
- Band karne ke liye notification ka "Band karo" ya Doctor tab ka "Screen share ON / OFF".
- Gemini API key zaroori hai. Android screen share ke dauran upar indicator dikhata hai, ye normal hai.
- Banking aur kuch secure apps screen capture block karti hain, wahan kaali screen dikhegi.

## Milestone 4: offline AI (model manager)

Do alag APK hain:
- **Normal APK** (Build Jarvis APK): jo ab tak chal rahi hai. Isme model download / import / mode switch sab hai, par offline engine nahi hai.
- **Offline APK** (Build Jarvis APK (offline experimental), sirf manual Run workflow se): isme Google LiteRT-LM engine judta hai. Ye experimental hai kyunki library ka exact version aur API pehle se verify nahi ho paya. Build fail ho to Actions ka error text bhej do.

Models tab mein:
- **AI mode:** Auto (pehle internet AI, fail ho to offline), Sirf online, Sirf offline.
- **Naya model jodo:** `.litertlm` file ka https link paste karke Download (resume hota hai, Wi-Fi only option), ya "phone se file chuno".
- **Mere models:** Use se active karo, ✕ se delete. "Active model test karo" se check karo.
- Neeche phone ki RAM ke hisaab se salah (recommended / slow / not recommended). Koi bhi model manually chun sakte ho.

## Abhi nahi hai (aage ke milestone)

- Offline speech (Vosk), "Jarvis" wake word
- Floating orb, Accessibility (doosre apps ke andar control)
- Vision, smart home, Telegram, PIN lock, backup


## Phone control (Accessibility)
Settings > Accessibility > Jarvis ON karo (Doctor tab mein button hai). Phir:
- "youtube pe bhojpuri gana play karo" - YouTube khulta hai aur pehla video play hota hai.
- "mummy ko whatsapp pe message bhejo ki main late aaunga" - pehle poochta hai, "haan" bolne par bhejta hai.
- "karo: <koi bhi kaam>" - jaise "karo: settings mein wifi kholo".
- "ruko" bolne par agent turant rukta hai. Bank/payment apps aur password fields mein kaam nahi karta.
Iske liye Groq ya Gemini key aur internet chahiye. Vivo par Autostart/battery settings na hon to Android service band kar sakta hai.


## Universal phone control (kisi bhi app mein)
Accessibility ON ho to bolo: "facebook pe meri latest post dikhao", "instagram mein reels dekho", "whatsapp pe chat padho".
- App ka naam + kaam bolo, Jarvis app kholkar screen padhta hai aur tap/scroll/type karta hai (max 28 step).
- Jin screens par text nahi hota, wo Gemini ko screen ki photo bhejkar samajhta hai (Android 11+, Gemini key chahiye).
- Post, comment, message bhejna, share, delete, follow, kharidna jaise kaam se pehle "haan/nahi" poochta hai.
- "ruko" bolne par turant ruk jata hai. Bank/payment apps, password, OTP kabhi nahi.
- System commands: "phone lock karo", "back jao", "home jao", "recent apps", "notification kholo", "quick settings".


## Privacy
Settings > Privacy: Privacy mode ON (default) = screen ki photo kabhi cloud ko nahi jaati, sirf text. Apni block list (jaise messages, gallery) bhi bana sakte ho.
"Cloud par kya bheja gaya, dekho" har cloud call ka time, provider aur size dikhata hai (content nahi).


## Floating orb
Doctor tab > "Floating orb ON / OFF". Pehli baar "Display over other apps" allow karo.
Orb kisi bhi app ke upar rehta hai: dabao to Jarvis sunta hai, kaam ke dauran dabao to turant ruk jata hai (STOP). Drag karke kahin bhi rakh sakte ho.
Neela = taiyaar, narangi = kaam kar raha hai, peela = tumhari haan/nahi ka intezaar.
