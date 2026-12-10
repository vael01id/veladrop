import { Check, Link2, Radio, X } from 'lucide-react';
import type { MutableRefObject, RefObject } from 'react';
import type { PendingGuestRequest, PendingPairRequest } from '../../../shared/ipc';
import { formatBytes } from '../../utils/format';

export interface PairApprovalCardsProps {
  incomingPair: PendingPairRequest | null;
  incomingGuest: PendingGuestRequest | null;
  pairCardRef: RefObject<HTMLDivElement | null>;
  pairRespondedRef: MutableRefObject<string | null>;
  guestRespondedRef: MutableRefObject<string | null>;
  onReportInteractiveRects: () => void;
}

export function PairApprovalCards({
  incomingPair,
  incomingGuest,
  pairCardRef,
  pairRespondedRef,
  guestRespondedRef,
  onReportInteractiveRects,
}: PairApprovalCardsProps) {
  return (
    <>
      {/* INCOMING PAIR REQUEST FLOATING CELESTIAL ISLAND (1-TAP AIRDROP/HMOS) */}
      {incomingPair &&
        (() => {
          const pairDigits = incomingPair.code.replace(/\D/g, '');
          const quietCode =
            pairDigits.length === 6
              ? `${pairDigits.slice(0, 3)} ${pairDigits.slice(3)}`
              : incomingPair.code.replace(/-/g, ' ');
          const pairRoute = incomingPair.peerLanIp
            ? 'LAN'
            : incomingPair.peerTailscaleIp
              ? 'Tailscale'
              : 'Nearby';
          return (
            <div
              ref={pairCardRef}
              className="hmos-pair-card celestial-island is-open"
              onAnimationEnd={onReportInteractiveRects}
            >
              <div className="hmos-pair-top">
                <div className="hmos-pair-badge">
                  <Link2 size={15} />
                </div>
                <div className="hmos-pair-copy">
                  <div className="hmos-pair-title">{incomingPair.peerName} wants to pair</div>
                  <div className="hmos-pair-sub">
                    {pairRoute} · {quietCode}
                  </div>
                </div>
              </div>

              <div className="hmos-pair-actions">
                <button
                  type="button"
                  className="island-pearl-btn"
                  onMouseDown={(e) => {
                    e.stopPropagation();
                  }}
                  onPointerDown={(e) => {
                    e.stopPropagation();
                    if (e.button === 0 && pairRespondedRef.current !== incomingPair.requestId) {
                      pairRespondedRef.current = incomingPair.requestId;
                      void window.vela.respondPair(incomingPair.requestId, true);
                    }
                  }}
                  onClick={(e) => {
                    e.stopPropagation();
                    if (pairRespondedRef.current !== incomingPair.requestId) {
                      pairRespondedRef.current = incomingPair.requestId;
                      void window.vela.respondPair(incomingPair.requestId, true);
                    }
                  }}
                >
                  <Check size={13} />
                  <span>Accept</span>
                </button>
                <button
                  type="button"
                  className="island-quiet-btn"
                  onMouseDown={(e) => {
                    e.stopPropagation();
                  }}
                  onPointerDown={(e) => {
                    e.stopPropagation();
                    if (e.button === 0 && pairRespondedRef.current !== incomingPair.requestId) {
                      pairRespondedRef.current = incomingPair.requestId;
                      void window.vela.respondPair(incomingPair.requestId, false);
                    }
                  }}
                  onClick={(e) => {
                    e.stopPropagation();
                    if (pairRespondedRef.current !== incomingPair.requestId) {
                      pairRespondedRef.current = incomingPair.requestId;
                      void window.vela.respondPair(incomingPair.requestId, false);
                    }
                  }}
                >
                  <X size={13} />
                  <span>Decline</span>
                </button>
              </div>
            </div>
          );
        })()}

      {/* INCOMING GUEST SHARE (EVERYONE 10m) APPROVAL CARD */}
      {incomingGuest && (
        <div
          ref={pairCardRef}
          className="hmos-pair-card celestial-island is-open"
          onAnimationEnd={onReportInteractiveRects}
        >
          <div className="hmos-pair-top">
            <div className="hmos-pair-badge">
              <Radio size={15} />
            </div>
            <div className="hmos-pair-copy">
              <div className="hmos-pair-title">{incomingGuest.fromName} wants to send (Guest)</div>
              <div className="hmos-pair-sub">
                {incomingGuest.fileName} · {formatBytes(incomingGuest.fileSize)}
              </div>
            </div>
          </div>

          <div className="hmos-pair-actions">
            <button
              type="button"
              className="island-pearl-btn"
              onMouseDown={(e) => {
                e.stopPropagation();
              }}
              onPointerDown={(e) => {
                e.stopPropagation();
                if (e.button === 0 && guestRespondedRef.current !== incomingGuest.requestId) {
                  guestRespondedRef.current = incomingGuest.requestId;
                  void window.vela.respondGuestRequest(incomingGuest.requestId, true);
                }
              }}
              onClick={(e) => {
                e.stopPropagation();
                if (guestRespondedRef.current !== incomingGuest.requestId) {
                  guestRespondedRef.current = incomingGuest.requestId;
                  void window.vela.respondGuestRequest(incomingGuest.requestId, true);
                }
              }}
            >
              <Check size={13} />
              <span>Accept</span>
            </button>
            <button
              type="button"
              className="island-quiet-btn"
              onMouseDown={(e) => {
                e.stopPropagation();
              }}
              onPointerDown={(e) => {
                e.stopPropagation();
                if (e.button === 0 && guestRespondedRef.current !== incomingGuest.requestId) {
                  guestRespondedRef.current = incomingGuest.requestId;
                  void window.vela.respondGuestRequest(incomingGuest.requestId, false);
                }
              }}
              onClick={(e) => {
                e.stopPropagation();
                if (guestRespondedRef.current !== incomingGuest.requestId) {
                  guestRespondedRef.current = incomingGuest.requestId;
                  void window.vela.respondGuestRequest(incomingGuest.requestId, false);
                }
              }}
            >
              <X size={13} />
              <span>Decline</span>
            </button>
          </div>
        </div>
      )}
    </>
  );
}
