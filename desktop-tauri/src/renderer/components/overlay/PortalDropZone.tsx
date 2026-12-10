import { Clipboard, X } from 'lucide-react';
import type { DragEvent } from 'react';
import type { EnrichedDevice } from '../../../shared/ipc';
import { DeviceIcon } from './OverlayPrimitives';
import { DROP_COMMIT_MAX_Y, type IngestStage } from './overlayConstants';

export interface PortalDropZoneProps {
  overlayMode: 'idle' | 'portal' | 'capsule';
  draggingFiles: boolean;
  inDropZone: boolean;
  portalDimmedByCancelZone: boolean;
  ingestStage: IngestStage;
  hasGenieCard: boolean;
  activeTarget: EnrichedDevice | null;
  statusMessage: string | null;
  proximityLockedDeviceId: string | null | undefined;
  onlinePairedTargets: EnrichedDevice[];
  onSetInDropZone: (inside: boolean) => void;
  onSetDraggingFiles: (dragging: boolean) => void;
  onDropIntoPortal: (e: DragEvent) => void;
  onPickFiles: () => void;
  onClipboardSend: () => void;
}

export function PortalDropZone({
  overlayMode,
  draggingFiles,
  inDropZone,
  portalDimmedByCancelZone,
  ingestStage,
  hasGenieCard,
  activeTarget,
  statusMessage,
  proximityLockedDeviceId,
  onlinePairedTargets,
  onSetInDropZone,
  onSetDraggingFiles,
  onDropIntoPortal,
  onPickFiles,
  onClipboardSend,
}: PortalDropZoneProps) {
  return (
    <div
      className={`celestial-drop-stage ${overlayMode === 'portal' ? 'is-open' : ''} ${
        draggingFiles && inDropZone ? 'is-dragging' : ''
      } ${portalDimmedByCancelZone ? 'is-cancel-zone' : ''}`}
      onDragEnter={(e) => {
        e.preventDefault();
        const inside = e.clientY <= DROP_COMMIT_MAX_Y;
        onSetInDropZone(inside);
        if (e.dataTransfer) e.dataTransfer.dropEffect = inside ? 'copy' : 'none';
        onSetDraggingFiles(true);
      }}
      onDragOver={(e) => {
        e.preventDefault();
        const inside = e.clientY <= DROP_COMMIT_MAX_Y;
        onSetInDropZone(inside);
        if (e.dataTransfer) e.dataTransfer.dropEffect = inside ? 'copy' : 'none';
        onSetDraggingFiles(true);
      }}
      onDrop={onDropIntoPortal}
      onClick={(e) => {
        if (e.target === e.currentTarget && !draggingFiles) {
          window.vela.closePortal();
        }
      }}
    >
      <div
        className={`celestial-whisper-stack ${
          ingestStage !== 'idle' || hasGenieCard ? 'is-ingesting' : ''
        }`}
      >
        <div
          className={`celestial-whisper-pill celestial-island ${
            draggingFiles && inDropZone ? 'is-armed' : ''
          } ${portalDimmedByCancelZone ? 'is-cancel-zone' : ''} ${
            !activeTarget ? 'is-unpaired' : ''
          }`}
          onClick={onPickFiles}
          title={activeTarget ? `Click to pick files for ${activeTarget.name}` : undefined}
        >
          <span
            className={`celestial-whisper-dot ${
              portalDimmedByCancelZone
                ? 'is-offline'
                : activeTarget?.online
                  ? 'is-online'
                  : 'is-offline'
            }`}
          />
          <span className="celestial-whisper-text">
            {statusMessage
              ? statusMessage
              : !activeTarget
                ? 'No paired device nearby'
                : portalDimmedByCancelZone
                  ? 'Release to cancel'
                  : draggingFiles
                    ? `Release to send · ${activeTarget.name}`
                    : proximityLockedDeviceId === activeTarget.deviceId
                      ? `Drop to send · ${activeTarget.name} · Nearby`
                      : `Drop to send · ${activeTarget.name}`}
          </span>

          {activeTarget && (
            <button
              type="button"
              className="celestial-mini-icon-btn"
              title={`Send clipboard to ${activeTarget.name}`}
              onPointerDown={(e) => e.stopPropagation()}
              onClick={(e) => {
                e.stopPropagation();
                onClipboardSend();
              }}
            >
              <Clipboard size={12} />
            </button>
          )}

          <button
            type="button"
            className="celestial-mini-icon-btn"
            title="Close (Esc)"
            onPointerDown={(e) => e.stopPropagation()}
            onClick={(e) => {
              e.stopPropagation();
              window.vela.closePortal();
            }}
          >
            <X size={12} />
          </button>
        </div>

        {onlinePairedTargets.length > 1 && (
          <div className="celestial-peer-switcher">
            {onlinePairedTargets.map((dev) => {
              const isSelected = activeTarget?.deviceId === dev.deviceId;
              return (
                <button
                  key={dev.deviceId}
                  type="button"
                  className={`celestial-peer-chip celestial-island ${isSelected ? 'is-active' : ''}`}
                  onPointerDown={(e) => e.stopPropagation()}
                  onDragEnter={(e) => {
                    e.preventDefault();
                    void window.vela.setActiveTarget(dev.deviceId);
                  }}
                  onClick={(e) => {
                    e.stopPropagation();
                    void window.vela.setActiveTarget(dev.deviceId);
                  }}
                >
                  <span className={`celestial-peer-dot ${isSelected ? 'is-active' : ''}`} />
                  <DeviceIcon kind={dev.kind} size={12} />
                  <span>{dev.name}</span>
                </button>
              );
            })}
          </div>
        )}
      </div>
    </div>
  );
}
