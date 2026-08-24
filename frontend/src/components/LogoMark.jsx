// Shared Fast Owl Mail logo mark — used in Sidebar and LoginPage.
export default function LogoMark({ size = 32 }) {
  const id = `lm_${size}`;
  return (
    <svg
      width={size}
      height={size}
      viewBox="0 0 32 32"
      xmlns="http://www.w3.org/2000/svg"
      style={{ flexShrink: 0 }}
    >
      <defs>
        <linearGradient id="linear-gradient-bg" x1="0" y1="0" x2="0" y2="1">
          <stop offset="0%" stop-color="#9b82ff"/>
          <stop offset="100%" stop-color="#5340d6"/>
        </linearGradient>
      </defs>

      {/* Background — accent gradient */}
      <circle cx="16" cy="16" r="15.5" fill="url(#linear-gradient-bg)"/>
      {/* Owl head/body */}
      <ellipse cx="16" cy="19" rx="12" ry="11" fill="#fefefe"/>
      {/* Left eye */}
      <circle cx="11" cy="16" r="3" fill="#5340d6"/>
      <circle cx="11" cy="15" r="1.2" fill="#fff"/>
      {/* Right eye */}
      <circle cx="21" cy="16" r="3" fill="#5340d6"/>
      <circle cx="21" cy="15" r="1.2" fill="#fff"/>
      {/* Beak */}
      <path d="M16 20 L14 24 L18 24 Z" fill="#5340d6"/>
      {/* Wings hint */}
      <path d="M6 22 Q10 20 16 24 Q22 20 26 22" fill="#5340d6" opacity="0.3"/>
      <rect width="32" height="32" rx="7.5" fill={`url(#tonal_${id})`}/>
      {/* Top-gloss highlight */}
      <rect width="32" height="16" rx="7.5" fill={`url(#sh_${id})`}/>

      {/* Envelope drop shadow */}
      <rect x="5" y="11.5" width="22" height="15" rx="2.5" fill="rgba(0,0,0,0.18)"/>
      {/* Envelope body */}
      <rect x="5" y="10.5" width="22" height="15" rx="2.5" fill="white"/>

      {/* Flap fold — subtle triangle shading */}
      <path
        d="M5,10.5 L16,20.5 L27,10.5 Z"
        fill="rgba(0,0,0,0.08)"
        clipPath={`url(#ec_${id})`}
      />
      {/* Flap crease line */}
      <path
        d="M5,10.5 L16,20.5 L27,10.5"
        fill="none"
        stroke="rgba(0,0,0,0.28)"
        strokeWidth="1.4"
        strokeLinejoin="round"
        clipPath={`url(#ec_${id})`}
      />

      {/* Bottom corner seam lines */}
      {/* Masked so they stop at the envelope body bottom edge */}
      <g clipPath={`url(#ec_${id})`}>
        <line x1="5"  y1="25.5" x2="13" y2="20" stroke="rgba(0,0,0,0.14)" strokeWidth="1.1"/>
        <line x1="27" y1="25.5" x2="19" y2="20" stroke="rgba(0,0,0,0.14)" strokeWidth="1.1"/>
      </g>
    </svg>
  );
}