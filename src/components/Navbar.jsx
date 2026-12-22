import AppearanceChoice from './Appearance';
import { useEffect, useRef, useState } from 'react';
import { Link, NavLink, useLocation, useNavigate } from 'react-router-dom';
import { Dialog, Menu } from '@headlessui/react';
import { ArrowRightStartOnRectangleIcon, EnvelopeIcon, Bars3Icon, XMarkIcon, Squares2X2Icon, InboxStackIcon, CalendarDaysIcon, BuildingOffice2Icon, UsersIcon, ClipboardDocumentListIcon, PlusIcon, ChevronDownIcon, ExclamationTriangleIcon, SparklesIcon, IdentificationIcon } from '@heroicons/react/24/outline';
import { useApp } from '../context/AppContext';
import NotificationsBell from './NotificationsBell';
import Brand from './Brand';
import api from '../api/axios';

const navigation = {
  CLIENT: [
    ['My workspace', [['/client/dashboard', 'My event plans', Squares2X2Icon], ['/client/inquiries', 'My inquiries', InboxStackIcon], ['/client/events', 'My events', CalendarDaysIcon]]],
    ['Plan with AICC', [['/client/venues', 'Explore venues', BuildingOffice2Icon]]],
  ],
  COORDINATOR: [
    ['Daily work', [['/coordinator/dashboard', 'Overview', Squares2X2Icon], ['/coordinator/inquiries', 'Client inquiries', InboxStackIcon], ['/coordinator/events', 'Events', ClipboardDocumentListIcon], ['/coordinator/incident-reviews', 'Incident reviews', ExclamationTriangleIcon]]],
    ['Plan & coordinate', [['/coordinator/venue-schedule', 'Venue schedule', BuildingOffice2Icon], ['/coordinator/calendar', 'Event calendar', CalendarDaysIcon], ['/coordinator/availability', 'Vendor availability', UsersIcon]]],
    ['Resources', [['/coordinator/venues', 'Venues', BuildingOffice2Icon], ['/coordinator/vendors', 'Vendors', UsersIcon], ['/coordinator/assistance', 'Updates & follow-ups', SparklesIcon]]],
  ],
  VENDOR: [['My workspace', [
    ['/vendor/dashboard', 'Overview', Squares2X2Icon],
    ['/vendor/assignments', 'My assignments', ClipboardDocumentListIcon],
    ['/vendor/open', 'Open requests', InboxStackIcon],
    ['/vendor/fayda', 'Fayda verification', IdentificationIcon],
  ]]],
  ADMIN: [
    ['Business', [['/admin/dashboard', 'Management overview', Squares2X2Icon]]],
    ['People & resources', [
      ['/admin/coordinators', 'Coordinators', UsersIcon],
      ['/admin/vendor-applications', 'Vendor applications', InboxStackIcon],
      ['/admin/vendors', 'Vendors', ClipboardDocumentListIcon],
      ['/admin/terminated-vendors', 'Terminated vendors', ExclamationTriangleIcon],
      ['/admin/venues', 'Venues', BuildingOffice2Icon],
    ]],
  ],
};
const roleLabels = { CLIENT: 'Client', COORDINATOR: 'Coordinator', VENDOR: 'Vendor', ADMIN: 'Administration' };
const desktopNavigation = '(min-width: 1024px)';
const shortcuts = {
  ADMIN: [['/admin/dashboard?view=revenue', 'Review revenue'], ['/admin/dashboard?view=demand', 'Explore unmet demand']],
  COORDINATOR: [['/coordinator/dashboard?view=work', 'Review follow-ups'], ['/coordinator/dashboard?view=overlaps', 'Compare competing proposals']],
};

export default function Navbar({ title }) {
  const { state: { currentUser }, logout } = useApp();
  const [open, setOpen] = useState(false);
  const [pageSearch, setPageSearch] = useState('');
  const [pendingIncidents, setPendingIncidents] = useState(0);
  const [emailNotifications, setEmailNotifications] = useState(currentUser?.emailNotifications !== false);
  const [emailSaving, setEmailSaving] = useState(false);
  useEffect(() => { setEmailNotifications(currentUser?.emailNotifications !== false); }, [currentUser?.emailNotifications]);
  const desktopSearch = useRef(null);
  const location = useLocation();
  const navigate = useNavigate();
  const closeNavigation = () => { setOpen(false); setPageSearch(''); };
  useEffect(() => { closeNavigation(); }, [location.pathname, location.search]);
  useEffect(() => {
    if (!['COORDINATOR', 'ADMIN'].includes(currentUser?.role)) return;
    let cancelled = false;
    const refresh = async () => {
      try {
        const { data } = await api.get('/incidents/pending/count');
        if (!cancelled) setPendingIncidents(Number(data) || 0);
      } catch {}
    };
    refresh();
    const timer = setInterval(refresh, 60000);
    return () => { cancelled = true; clearInterval(timer); };
  }, [currentUser?.id, currentUser?.role, location.pathname]);
  useEffect(() => {
    const desktop = window.matchMedia(desktopNavigation);
    function shortcut(event) {
      if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 'k' && currentUser) {
        event.preventDefault();
        setPageSearch('');
        if (desktop.matches) desktopSearch.current?.focus();
        else setOpen(true);
      }
    }
    function resize(event) {
      if (event.matches) closeNavigation();
    }
    window.addEventListener('keydown', shortcut);
    desktop.addEventListener('change', resize);
    return () => {
      window.removeEventListener('keydown', shortcut);
      desktop.removeEventListener('change', resize);
    };
  }, [currentUser]);
  if (!currentUser) return null;
  const groups = navigation[currentUser.role] || [];
  const query = pageSearch.trim().toLowerCase();
  const taskLinks = (shortcuts[currentUser.role] || []).filter(([, label]) => label.toLowerCase().includes(query));
  const filteredGroups = groups.map(([label,items]) => [label, items.filter(([,text]) =>
    (label + ' ' + text).toLowerCase().includes(query))]).filter(([,items]) => items.length);
  const role = roleLabels[currentUser.role] || 'Workspace';
  const name = currentUser.fullName || currentUser.name || currentUser.username || 'Account';
  const initials = name.split(' ').filter(Boolean).slice(0, 2).map(word => word[0]).join('').toUpperCase();
  const signOut = () => { logout(); closeNavigation(); navigate('/'); };
  const toggleEmailNotifications = async () => {
    const next = !emailNotifications;
    setEmailSaving(true);
    try {
      const { data } = await api.patch('/users/me/email-notifications', { enabled: next });
      setEmailNotifications(data.emailNotifications !== false);
    } catch {
      setEmailNotifications(!next);
    } finally {
      setEmailSaving(false);
    }
  };
  const renderSidebar = (searchRef) => <>
    <div className="nav-brand"><Brand light compact /><span className="nav-edition">{role} workspace</span></div>
    {currentUser.role === 'CLIENT' && (
      <NavLink to="/client/new-inquiry" className="nav-primary" onClick={closeNavigation}>
        <PlusIcon aria-hidden="true" />Plan an event
      </NavLink>
    )}
    <label className="workspace-finder">
      <span className="sr-only">Find a page</span>
      <input ref={searchRef} type="search" aria-keyshortcuts="Control+k Meta+k"
        value={pageSearch} onChange={event => setPageSearch(event.target.value)} placeholder="Find a page" />
    </label>
    {!taskLinks.length && !filteredGroups.length && <p className="nav-empty" role="status">No matching pages.</p>}
    <nav aria-label="Workspace navigation" className="nav-groups">
      {filteredGroups.map(([label, items]) => (
        <div key={label} className="nav-group">
          <p>{label}</p>
          {items.map(([path, text, Icon]) => (
            <NavLink key={path} to={path} onClick={closeNavigation} className="nav-item">
              <Icon aria-hidden="true" /><span>{text}</span>
              {path === '/coordinator/incident-reviews' && pendingIncidents > 0 && (
                <span className="command-count" aria-label={`${pendingIncidents} pending reports`}>{pendingIncidents}</span>
              )}
            </NavLink>
          ))}
        </div>
      ))}
      {taskLinks.length > 0 && <div className="nav-group">
        <p>Quick actions</p>
        {taskLinks.map(([path, label]) => (
          <Link key={path} to={path} onClick={closeNavigation} className="nav-item">{label}</Link>
        ))}
      </div>}
    </nav>
  </>;

  return <>
    <aside className="workspace-sidebar workspace-sidebar-desktop">{renderSidebar(desktopSearch)}</aside>
    <Dialog open={open} onClose={closeNavigation} className="relative z-[70]">
      <div className="fixed inset-0 bg-slate-950/50" aria-hidden="true" />
      <Dialog.Panel className="workspace-sidebar command-drawer">
        <Dialog.Title className="sr-only">Workspace navigation</Dialog.Title>
        <button type="button" aria-label="Close navigation" onClick={closeNavigation} className="nav-close">
          <XMarkIcon aria-hidden="true" />
        </button>
        {renderSidebar()}
      </Dialog.Panel>
    </Dialog>
    <header className="command-header">
      <div className="command-mast">
        <div className="command-context">
          <button type="button" className="workspace-menu-button" aria-haspopup="dialog" aria-expanded={open}
            onClick={() => setOpen(true)}>
            <Bars3Icon aria-hidden="true" />Menu
            {pendingIncidents > 0 && (
              <span className="command-count" aria-label={`${pendingIncidents} pending incident reviews`}>{pendingIncidents}</span>
            )}
          </button>
          <span className="command-location">{title}</span>
        </div>
        <div className="topbar-account">
          <AppearanceChoice />
          <NotificationsBell />
          <span className="account-divider" />
          <Menu as="div" className="relative">
            <Menu.Button className="account-button">
              <span className="account-avatar" aria-hidden="true">{initials}</span>
              <span className="account-name"><strong>{name}</strong><small>{role}</small></span>
              <ChevronDownIcon className="h-4 w-4" aria-hidden="true" />
              <span className="sr-only">Account menu</span>
            </Menu.Button>
            <Menu.Items className="account-menu">
              <div className="account-menu-identity"><strong>{name}</strong><span>{role} workspace</span></div>
              <Menu.Item>{({ active }) => (
                <button type="button" className={active ? 'is-focused' : ''} disabled={emailSaving}
                  onClick={event => { event.preventDefault(); toggleEmailNotifications(); }}
                  aria-pressed={emailNotifications}>
                  <EnvelopeIcon aria-hidden="true" />Email notifications: {emailNotifications ? 'On' : 'Off'}
                </button>
              )}</Menu.Item>
              <Menu.Item>{({ active }) => (
                <button type="button" className={active ? 'is-focused' : ''} onClick={signOut}>
                  <ArrowRightStartOnRectangleIcon aria-hidden="true" />Sign out
                </button>
              )}</Menu.Item>
            </Menu.Items>
          </Menu>
        </div>
      </div>
    </header>
  </>;
}
