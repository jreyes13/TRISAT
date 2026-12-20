import React from 'react';
import { Download, ArrowLeft, BookOpen, Sun, Moon } from 'lucide-react';

export type ActiveTab = 'home' | 'planner' | 'cockpit' | 'threats' | 'hardware' | 'architecture' | 'logs' | 'downloads';

interface NavbarProps {
  activeTab: ActiveTab;
  onSelectTab: (tab: ActiveTab) => void;
  theme: 'dark' | 'light';
  onToggleTheme: () => void;
}

export const Navbar: React.FC<NavbarProps> = ({ activeTab, onSelectTab, theme, onToggleTheme }) => {
  return (
    <header className="sticky top-0 z-50 bg-slate-950/85 backdrop-blur-xl border-b border-slate-800/80 px-4 lg:px-8 py-3">
      <div className="max-w-7xl mx-auto flex flex-wrap items-center justify-between gap-3">
        {/* Brand & Identity */}
        <button
          onClick={() => onSelectTab('home')}
          className="flex items-center gap-3 text-left cursor-pointer group"
          title="TRISAT Home"
        >
          <div className="w-10 h-10 rounded-xl overflow-hidden border border-slate-700/60 shadow-lg shadow-cyan-950/40 shrink-0 bg-slate-900">
            <img src="./app_icon.png" alt="TRISAT App Icon" className="w-full h-full object-cover" />
          </div>

          <div>
            <div className="flex items-center gap-2">
              <h1 className="text-base font-extrabold tracking-tight text-white group-hover:text-cyan-300 transition">
                TRISAT
              </h1>
              <span className="px-2 py-0.5 rounded-full text-[10px] font-mono font-bold bg-cyan-500/10 text-cyan-400 border border-cyan-500/30">
                v2.5 WEB
              </span>
            </div>
            <p className="text-[11px] text-slate-400 font-medium hidden sm:block">
              Tri-Band GNSS · Galileo OSNMA &amp; HAS PPP
            </p>
          </div>
        </button>

        {/* Minimal Header Actions */}
        <div className="flex items-center gap-2">
          <button
            onClick={() => onSelectTab('hardware')}
            className={`flex items-center gap-1.5 px-3 py-1.5 rounded-xl text-xs font-semibold border transition cursor-pointer ${
              activeTab === 'hardware'
                ? 'bg-cyan-500 text-slate-950 border-cyan-500 shadow-md shadow-cyan-500/20'
                : 'bg-slate-900/90 hover:bg-slate-800 text-slate-300 hover:text-white border-slate-800'
            }`}
          >
            <BookOpen className="w-3.5 h-3.5" />
            <span>Docs &amp; HW</span>
          </button>

          <button
            onClick={() => onSelectTab('downloads')}
            className={`flex items-center gap-1.5 px-3 py-1.5 rounded-xl text-xs font-semibold border transition cursor-pointer ${
              activeTab === 'downloads'
                ? 'bg-emerald-500 text-slate-950 border-emerald-500 shadow-md shadow-emerald-500/20'
                : 'bg-emerald-500/10 hover:bg-emerald-500/20 text-emerald-300 border-emerald-500/30'
            }`}
          >
            <Download className="w-3.5 h-3.5" />
            <span>Downloads</span>
          </button>

          <button
            onClick={onToggleTheme}
            className="p-2 rounded-xl bg-slate-900/90 hover:bg-slate-800 text-slate-300 hover:text-white border border-slate-800 transition cursor-pointer"
            title={theme === 'dark' ? 'Switch to Light (Day) mode' : 'Switch to Dark (Night) mode'}
            aria-label="Toggle color theme"
          >
            {theme === 'dark' ? <Sun className="w-4 h-4 text-amber-400" /> : <Moon className="w-4 h-4 text-cyan-600" />}
          </button>

          <a
            href="https://jreyes13.net"
            className="flex items-center gap-1.5 px-3 py-1.5 rounded-xl bg-slate-900/90 hover:bg-slate-800 text-slate-300 hover:text-white border border-slate-800 text-xs font-medium transition cursor-pointer"
            title="Back to jreyes13.net"
          >
            <ArrowLeft className="w-3.5 h-3.5 text-cyan-400" />
            <span className="hidden sm:inline">jreyes13.net</span>
          </a>
        </div>
      </div>
    </header>
  );
};
