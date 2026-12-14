import { useEffect, useRef, useState } from "react";
import { createRoot } from "react-dom/client";
import {
  Download,
  BadgeDollarSign,
  Menu,
  X,
  ServerOff,
  DatabaseZap,
  Timer,
  WifiOff,
  MessageSquare,
  Smartphone,
  ArrowRight,
  Check,
  Users,
  AudioLines,
  LockKeyhole,
  Eraser,
  MonitorOff,
  Plus,
  Terminal,
  ShieldCheck,
  CirclePlay,
  Radio,
  Zap,
  type LucideIcon,
} from "lucide-react";
import "@fontsource/anton/latin-400.css";
import "@fontsource/space-grotesk/latin-500.css";
import "@fontsource/space-grotesk/latin-700.css";
import "@fontsource/ibm-plex-mono/latin-600.css";
import "./style.css";

const links = ["Features", "How It Works", "Security", "FAQ"];
const stats: [LucideIcon, string, string][] = [
  [ServerOff, "0", "Servers"],
  [DatabaseZap, "0", "Stored chats"],
  [Timer, "60s", "Photo self-destruct"],
  [WifiOff, "100%", "Offline"],
];
const features: [LucideIcon, string, string][] = [
  [
    MessageSquare,
    "Offline personal chat",
    "Send a private message straight to a nearby phone, even without cell service.",
  ],
  [
    Users,
    "Offline group chat",
    "Keep your group together on campus, on a trip or at a crowded show.",
  ],
  [
    Timer,
    "Photo self-destruct",
    "Shared photos disappear 60 seconds after the recipient views them.",
  ],
  [
    AudioLines,
    "Voice messages",
    "Send a voice note when you have more to say than you want to type.",
  ],
  [
    LockKeyhole,
    "End-to-end encryption",
    "Each session starts with a fresh key to keep messages between participants.",
  ],
  [
    Eraser,
    "Session wipe",
    "Close the session to clear the conversation from memory.",
  ],
  [
    MonitorOff,
    "Screenshot block",
    "GhostMesh blocks screenshots and screen recordings in the chat.",
  ],
  [
    DatabaseZap,
    "Zero storage",
    "Chats stay in memory. GhostMesh saves no message history to your phone.",
  ],
];
const steps: [LucideIcon, string, string][] = [
  [
    Smartphone,
    "Open GhostMesh",
    "Open the app on each Android phone. You can leave mobile data off.",
  ],
  [
    Radio,
    "Connect nearby phones",
    "Find the people nearby you want to chat with and start a personal or group session.",
  ],
  [
    ShieldCheck,
    "Chat securely",
    "Share messages, photos and voice notes. Close the session to wipe the chat.",
  ],
];
const rowIcons = [WifiOff, DatabaseZap, ServerOff, Timer, Eraser];
const rows = [
  ["Internet needed", "No", "Usually"],
  ["Chats stored", "Memory only", "Often on device or in the cloud"],
  ["Servers involved", "No", "Usually"],
  ["Photo auto-delete", "60s after viewing", "Varies by app and settings"],
  ["Session wipe", "On close", "Often manual"],
];
const topics = [WifiOff, Radio, Eraser, BadgeDollarSign, Smartphone];
const faq = [
  [
    "Does it need internet?",
    "No. Once installed, GhostMesh connects directly to nearby phones. Everyone in the chat needs the app.",
  ],
  [
    "How far does it work?",
    "Range depends on the phones and their surroundings. Walls and crowds can reduce it. If you lose the connection, try moving closer.",
  ],
  [
    "Are chats really deleted?",
    "GhostMesh clears the in-memory chat when the session ends. It cannot prevent someone from copying information by hand or photographing a screen with another device.",
  ],
  [
    "Is it free?",
    "Yes. GhostMesh V1.0 is a free direct APK download, and offline chats use no mobile data.",
  ],
  [
    "Which Android version do I need?",
    "Android 8.0 or newer, with Google Play services for Nearby Connections. Bluetooth and Wi-Fi must be switched on; internet is not used.",
  ],
];
function Logo({ close }: { close?: () => void }) {
  return (
    <a onClick={close} href="#top" aria-label="GhostMesh home">
      <img
        className="logo"
        src="/logo-lockup.png"
        alt="GhostMesh"
        width="2206"
        height="512"
      />
    </a>
  );
}
function APK() {
  return (
    <a className="btn" href="/download/GhostMesh-v1.0.apk" download>
      <Download size={20} />
      Download APK
    </a>
  );
}
function Links({ close }: { close?: () => void }) {
  return links.map((label) => (
    <a
      onClick={close}
      key={label}
      href={"#" + label.toLowerCase().replaceAll(" ", "-")}
    >
      {label}
    </a>
  ));
}
function Header() {
  const [open, setOpen] = useState(false);
  const toggle = useRef<HTMLButtonElement>(null);
  return (
    <header
      onKeyDown={(e) => {
        if (e.key === "Escape") {
          setOpen(false);
          toggle.current?.focus();
        }
      }}
      onBlur={(e) => {
        if (!e.currentTarget.contains(e.relatedTarget)) setOpen(false);
      }}
    >
      <div className="wrap flex items-center justify-between">
        <Logo close={() => setOpen(false)} />
        <button
          ref={toggle}
          className="toggle"
          aria-controls="nav"
          aria-expanded={open}
          aria-label="Toggle navigation"
          onClick={() => setOpen(!open)}
        >
          {open ? <X /> : <Menu />}
        </button>
        <nav id="nav" className={open ? "open" : ""}>
          <Links close={() => setOpen(false)} />
          <APK />
        </nav>
        <div className="desktop">
          <APK />
        </div>
      </div>
    </header>
  );
}
function Hero() {
  return (
    <>
      <section className="intro">
        <div className="wrap hero grid items-center">
          <div className="pitch">
            <div className="status">
              <Radio size={18} /> Offline messaging for Android
            </div>
            <h1>
              Chat offline.
              <br />
              <span>Leave no trace.</span>
            </h1>
            <p>
              Send texts, photos and voice messages directly between nearby
              phones. End-to-end encrypted. No internet needed.
            </p>
            <div className="actions flex flex-wrap gap-4">
              <APK />
              <a className="btn secondary" href="#how-it-works">
                <CirclePlay size={20} />
                See How It Works
              </a>
            </div>
          </div>
          <div className="art" aria-hidden="true">
            <div className="rings">
              <i />
              <i />
              <i />
            </div>
            <img src="/phone-mockup-art.png" className="phone" alt="" />
            <img
              src="/ghost-mascot.png"
              fetchPriority="high"
              className="ghost"
              alt=""
            />
            <img src="/offline-badge.png" className="badge" alt="" />
            <b>
              <ShieldCheck size={18} /> E2E ENCRYPTED
            </b>
            <Zap className="bolt" />
            <Plus className="cross" />
          </div>
        </div>
        <dl className="wrap stats grid grid-cols-2 md:grid-cols-4">
          {stats.map(([Icon, value, label]) => (
            <div key={label}>
              <dt>
                <Icon />
                <span>{label}</span>
              </dt>
              <dd>{value}</dd>
            </div>
          ))}
        </dl>
      </section>
      <div className="tapes" aria-hidden="true">
        {[
          "Nearby chat • Private by design • GhostMesh • ",
          "No internet • No servers • No trace • End-to-end encrypted • ",
        ].map((line) => (
          <div className="ticker" key={line}>
            <div>{line.repeat(12)}</div>
          </div>
        ))}
      </div>
    </>
  );
}
function App() {
  useEffect(() => {
    const observer = new IntersectionObserver((entries) =>
      entries.forEach((e) => {
        if (e.isIntersecting) {
          e.target.classList.add("visible");
          observer.unobserve(e.target);
        }
      }),
    );
    document
      .querySelectorAll("main > .block-section")
      .forEach((el) => observer.observe(el));
    return () => observer.disconnect();
  }, []);
  return (
    <div id="top">
      <a className="skip" href="#main">
        Skip to content
      </a>
      <Header />
      <main id="main">
        <Hero />
        <section className="wrap block-section" id="features">
          <h2>
            Offline <span>features.</span>
          </h2>
          <div className="feature-grid">
            {features.map(([Icon, name, text], i) => (
              <article className="feature" key={name}>
                <div className="cover" aria-hidden="true">
                  <Icon size={20} />
                  <div
                    className="sticker"
                    style={{
                      backgroundPosition:
                        ((i % 4) * 100) / 3 + "% " + (i < 4 ? 0 : 100) + "%",
                    }}
                  />
                </div>
                <h3>{name}</h3>
                <p>{text}</p>
              </article>
            ))}
          </div>
        </section>
        <section className="wrap block-section" id="how-it-works">
          <h2>
            How it <span>works.</span>
          </h2>
          <div className="steps">
            {steps.map(([Icon, title, text], i) => (
              <article key={title}>
                <div className="cut">
                  <div className="step-top">
                    <Icon size={48} />
                    <code>
                      <Terminal />
                      STEP <b>0{i + 1}</b>
                    </code>
                  </div>
                  <h3>{title}</h3>
                  <p>{text}</p>
                </div>
                {i < 2 && <ArrowRight className="next" aria-hidden="true" />}
              </article>
            ))}
          </div>
        </section>
        <section
          id="security"
          className="wrap block-section grid gap-10 md:grid-cols-2 items-center"
        >
          <div>
            <img
              src="/shield-lock.png"
              loading="lazy"
              alt=""
              className="shield"
            />
            <h2>
              Session <span>security.</span>
            </h2>
            <p>
              Nearby phones use a fresh encryption key for each session.
              Messages travel directly between devices and stay in memory until
              you close the chat.
            </p>
          </div>
          <div className="terminal">
            <code>
              <Terminal /> Handshake demo
            </code>
            <samp>
              &gt; Finding nearby phones…
              <br />
              &gt; Direct connection established
              <br />
              &gt; Creating fresh session key…
              <br />
              &gt; End-to-end encryption enabled
              <br />
              &gt; Storage mode: memory only
              <br />
              <strong>[CONNECTED]</strong> <i />
            </samp>
          </div>
        </section>
        <section className="wrap block-section">
          <h2>
            How we <span>compare.</span>
          </h2>
          <table aria-label="Messaging app comparison">
            <thead>
              <tr>
                <th scope="col">Feature</th>
                <th scope="col">
                  <span>
                    <img src="/logo-mark.png" alt="" />
                    GhostMesh
                  </span>
                  <b aria-hidden="true">VS</b>
                </th>
                <th scope="col">Typical messaging apps</th>
              </tr>
            </thead>
            <tbody>
              {rows.map(([label, a, b], i) => {
                const Icon = rowIcons[i];
                return (
                  <tr key={label}>
                    <th scope="row">
                      <span>
                        <Icon />
                        {label}
                      </span>
                    </th>
                    <td>
                      <span>
                        <Check />
                        {a}
                      </span>
                    </td>
                    <td>{b}</td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </section>
        <section className="wrap block-section" id="faq">
          <div className="faq-intro">
            <h2>
              FAQ<span>.</span>
            </h2>
            <div className="faq-art" aria-hidden="true">
              <img src="/ghost-mascot.png" loading="lazy" alt="" />
              <b>?!</b>
            </div>
          </div>
          <div className="questions">
            {faq.map(([q, a], i) => {
              const Topic = topics[i];
              return (
                <details key={q} open={i === 0}>
                  <summary>
                    <Topic aria-hidden="true" />
                    {q}
                    <Plus aria-hidden="true" />
                  </summary>
                  <p>
                    <img src="/logo-mark.png" alt="" />
                    {a}
                  </p>
                </details>
              );
            })}
          </div>
        </section>
        <section id="download" className="wrap block-section text-center">
          <div className="ghost-cut">
            <img loading="lazy" src="/mesh-nodes.png" className="mesh" alt="" />
            <img
              src="/logo-mark.png"
              className="mx-auto w-28"
              alt="GhostMesh"
            />
            <code>Android V1.0</code>
            <h2>
              Go <span>offline.</span>
            </h2>
            <APK />
            <p>Install the APK directly — no Play Store needed</p>
          </div>
        </section>
      </main>
      <footer className="wrap">
        <div>
          <Logo />
          <p>Private chats between nearby phones.</p>
        </div>
        <nav aria-label="Footer">
          <Links />
        </nav>
        <small>
          <span>Developer: Saptarshi Ghosh</span>
          <span>Made in India</span>
          <span>Android V1.0</span>
          <a href="/docs.html">Docs</a>
          <span>© 2026 GhostMesh</span>
        </small>
      </footer>
    </div>
  );
}
createRoot(document.getElementById("root")!).render(<App />);
