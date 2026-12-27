import { Icon } from './Icon.jsx';
import './chatAvatar.css';

export function ChatAvatar({ genie = false }) {
  return <span className={`chat-avatar chat-avatar-${genie ? 'genie' : 'member'}`} aria-hidden="true">
    <Icon name={genie ? 'sparkles' : 'user'} size={16} />
  </span>;
}
