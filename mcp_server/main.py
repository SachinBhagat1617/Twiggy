from twiggy_mcp.config import Settings
from twiggy_mcp.server import create_app

app = create_app(Settings.from_env())

