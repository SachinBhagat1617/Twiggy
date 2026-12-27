const paths = {
  arrowDown: 'M12 5v14m-6-6 6 6 6-6',
  arrowLeft: 'M19 12H5m6 6-6-6 6-6',
  arrowRight: 'M5 12h14m-6-6 6 6-6 6',
  bag: 'M5 7h14l1.5 13h-17L5 7Zm4 2V6a3 3 0 0 1 6 0v3',
  cart: 'M2 4h3l3 12h11l2-8H6m3 12h.01m9 0h.01',
  chat: 'M4 5h16v12H9l-5 3V5Zm4 4h8m-8 4h5',
  check: 'm5 12 4 4L19 6',
  chef: 'M7 15a4 4 0 1 1 1-7 4 4 0 0 1 8 0 4 4 0 1 1 1 7v5H7v-5Zm0 2h10',
  chevronDown: 'm6 9 6 6 6-6',
  clock: 'M22 12a10 10 0 1 1-20 0 10 10 0 0 1 20 0Zm-10-5v5l3 2',
  compass: 'M22 12a10 10 0 1 1-20 0 10 10 0 0 1 20 0Zm-6-4-2 6-6 2 2-6 6-2Z',
  flame: 'M12 22a7 7 0 0 0 7-7c0-5-4-7-5-12-3 2-5 5-4 9-2 0-3-1-3-3-2 2-3 4-3 6a8 8 0 0 0 8 7Zm0 0a3 3 0 0 0 3-3c0-2-1-3-3-5-2 2-3 3-3 5a3 3 0 0 0 3 3Z',
  info: 'M22 12a10 10 0 1 1-20 0 10 10 0 0 1 20 0Zm-10-1v6m0-10h.01',
  leaf: 'M20 4C9 3 4 8 5 14c1 6 10 7 13 0 1-3 0-6 2-10ZM4 20l10-10',
  logIn: 'M13 4h6v16h-6m-2-4 4-4-4-4m4 4H3',
  logOut: 'M11 4H5v16h6m2-12 4 4-4 4m4-4H9',
  mapPin: 'M19 10c0 5-7 11-7 11S5 15 5 10a7 7 0 1 1 14 0Zm-4 0a3 3 0 1 1-6 0 3 3 0 0 1 6 0Z',
  mic: 'M9 5a3 3 0 1 1 6 0v6a3 3 0 1 1-6 0V5Zm-4 6a7 7 0 0 0 14 0m-7 7v4m-3 0h6',
  minus: 'M5 12h14',
  moon: 'M20.8 14.7A9 9 0 0 1 9.3 3.2 9 9 0 1 0 20.8 14.7Z',
  package: 'm3 7 9-4 9 4v10l-9 4-9-4V7Zm0 0 9 4 9-4m-9 4v10M8 5l9 4',
  people: 'M15 21v-2a4 4 0 0 0-4-4H7a4 4 0 0 0-4 4v2m19 0v-2a4 4 0 0 0-3-4M13 7a4 4 0 1 1-8 0 4 4 0 0 1 8 0Zm3-4a4 4 0 0 1 0 8',
  plug: 'M7 3v6m10-6v6M5 9h14v2a7 7 0 0 1-14 0V9Zm7 9v3',
  plus: 'M12 5v14m-7-7h14',
  receipt: 'M5 3l3 2 4-2 4 2 3-2v18l-3-2-4 2-4-2-3 2V3Zm4 6h6m-6 4h6',
  scooter: 'M2 17h3l2-4h6l-2 4h4m2-1-2-9h-3m-5 5 2 2m-3 5a2 2 0 1 0-4 0 2 2 0 0 0 4 0Zm15 0a2 2 0 1 0-4 0 2 2 0 0 0 4 0Z',
  send: 'm22 2-7 20-4-9-9-4 20-7Zm0 0L11 13',
  settings: 'M4 7h16M4 17h16M8 5v4m8 6v4M4 12h16m-8-2v4',
  shield: 'M12 22c4-2 8-5 8-11V5l-8-3-8 3v6c0 6 4 9 8 11Zm-3-10 2 2 4-4',
  sparkles: 'm11 3 2 6 6 2-6 2-2 6-2-6-6-2 6-2 2-6Zm7 11 1 3 3 1-3 1-1 3-1-3-3-1 3-1 1-3Z',
  star: 'm12 3 2.8 5.7 6.2.9-4.5 4.4 1.1 6.2-5.6-3-5.6 3 1.1-6.2L3 9.6l6.2-.9L12 3Z',
  stop: 'M6 6h12v12H6z',
  sun: 'M12 2v2m0 16v2M2 12h2m16 0h2M5 5l1.5 1.5m11 11L19 19M5 19l1.5-1.5m11-11L19 5m-3 7a4 4 0 1 1-8 0 4 4 0 0 1 8 0Z',
  sunrise: 'M3 19h18M8 15a4 4 0 1 1 8 0M12 4v3M5 8l2 2m10 0 2-2M3 14h2m14 0h2',
  thermometer: 'M10 14V5a2 2 0 1 1 4 0v9a4 4 0 1 1-4 0Zm2-5v9',
  trash: 'M4 6h16m-10 0V3h4v3M6 6l1 15h10l1-15m-8 4v7m4-7v7',
  utensils: 'M4 3v6a3 3 0 0 0 6 0V3M7 3v19m10 0V3c-3 2-4 5-4 9h4',
  user: 'M20 21v-2a5 5 0 0 0-5-5H9a5 5 0 0 0-5 5v2m12-14a4 4 0 1 1-8 0 4 4 0 0 1 8 0Z',
  volume: 'M3 9v6h4l5 4V5L7 9H3Zm13 0a4 4 0 0 1 0 6m2-9a8 8 0 0 1 0 12',
  x: 'm6 6 12 12M18 6 6 18',
};

export function Icon({ name, size = 20, className }) {
  return (
    <svg className={className} width={size} height={size} viewBox="0 0 24 24" fill="none"
      stroke="currentColor" strokeWidth="1.75" strokeLinecap="round" strokeLinejoin="round"
      focusable="false" aria-hidden="true">
      <path d={paths[name]} />
    </svg>
  );
}
