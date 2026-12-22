import React from 'react';

const actorStyles = {
  System: { text: 'text-indigo-800', bg: 'bg-indigo-100' },
  Client: { text: 'text-indigo-700', bg: 'bg-indigo-100' },
  Vendor: { text: 'text-amber-700', bg: 'bg-amber-100' },
  Coordinator: { text: 'text-rose-700', bg: 'bg-rose-100' },
};

const Timeline = ({ entries }) => (
  <div className="flow-root">
    <ul className="-mb-8">
      {entries.map((entry, idx) => (
        <li key={entry.id || idx}>
          <div className="relative pb-8">
            {idx < entries.length - 1 && (
              <span className="absolute left-4 top-4 -ml-px h-full w-0.5 bg-slate-200" />
            )}
            <div className="relative flex space-x-3">
              <div>
                <span className={`h-8 w-8 rounded-full flex items-center justify-center ring-8 ring-white ${(actorStyles[entry.actor] || actorStyles.System).bg}`}>
                  <span className="text-xs font-bold">{entry.actor[0]}</span>
                </span>
              </div>
              <div className="flex-1 min-w-0">
                <div className="text-sm text-slate-500">
                  <span className={`font-medium ${(actorStyles[entry.actor] || actorStyles.System).text}`}>
                    {entry.actor}
                  </span>
                  {' '}
                  <span className="text-slate-400">·</span>
                  {' '}
                  {new Date(entry.timestamp).toLocaleString()}
                </div>
                <div className="mt-0.5 text-sm text-slate-700">
                  {entry.description}
                  {entry.fromStatus && (
                    <span className="text-xs text-slate-400 ml-1">
                      ({entry.fromStatus} → {entry.toStatus})
                    </span>
                  )}
                </div>
              </div>
            </div>
          </div>
        </li>
      ))}
    </ul>
  </div>
);

export default Timeline;